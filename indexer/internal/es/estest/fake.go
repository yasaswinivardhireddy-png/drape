// Package estest is an in-memory fake of the Elasticsearch endpoints the indexer uses, served over
// httptest, with real external-versioning semantics and injectable failures.
package estest

import (
	"bufio"
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
)

// Doc is a stored document.
type Doc struct {
	Version int64
	Source  map[string]any
}

// Fake is a fake Elasticsearch.
type Fake struct {
	*httptest.Server

	mu         sync.Mutex
	docs       map[string]Doc
	indexed    bool
	failNext   int
	failStatus int
	itemStatus map[string][]int
	requests   int
	mapping    []byte
}

// New starts a fake.
func New() *Fake {
	f := &Fake{docs: map[string]Doc{}, itemStatus: map[string][]int{}}
	f.Server = httptest.NewServer(http.HandlerFunc(f.serve))
	return f
}

// FailRequests makes the next n bulk requests fail as a whole with status (e.g. 503 or 429).
func (f *Fake) FailRequests(n, status int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.failNext, f.failStatus = n, status
}

// FailItem makes the next writes of id return the given statuses, one per attempt.
func (f *Fake) FailItem(id string, statuses ...int) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.itemStatus[id] = append(f.itemStatus[id], statuses...)
}

// Get returns a stored document.
func (f *Fake) Get(id string) (Doc, bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	d, ok := f.docs[id]
	return d, ok
}

// Len is the number of stored documents.
func (f *Fake) Len() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return len(f.docs)
}

// Requests is the number of bulk requests received.
func (f *Fake) Requests() int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.requests
}

// Mapping is the body of the index creation request, if any.
func (f *Fake) Mapping() []byte {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.mapping
}

func (f *Fake) serve(w http.ResponseWriter, r *http.Request) {
	f.mu.Lock()
	defer f.mu.Unlock()
	switch {
	case r.Method == http.MethodHead:
		if f.indexed {
			w.WriteHeader(http.StatusOK)
		} else {
			w.WriteHeader(http.StatusNotFound)
		}
	case r.Method == http.MethodPut && !strings.Contains(r.URL.Path, "_"):
		var buf bytes.Buffer
		_, _ = buf.ReadFrom(r.Body)
		if !json.Valid(buf.Bytes()) {
			http.Error(w, `{"error":"bad mapping"}`, http.StatusBadRequest)
			return
		}
		f.mapping = buf.Bytes()
		f.indexed = true
		_, _ = w.Write([]byte(`{"acknowledged":true}`))
	case r.Method == http.MethodPost && strings.HasSuffix(r.URL.Path, "/_bulk"):
		f.bulk(w, r)
	default:
		http.NotFound(w, r)
	}
}

func (f *Fake) bulk(w http.ResponseWriter, r *http.Request) {
	f.requests++
	if f.failNext > 0 {
		f.failNext--
		http.Error(w, `{"error":"unavailable"}`, f.failStatus)
		return
	}
	sc := bufio.NewScanner(r.Body)
	sc.Buffer(make([]byte, 1<<20), 64<<20)
	var items []map[string]any
	for sc.Scan() {
		var meta map[string]map[string]any
		if err := json.Unmarshal(sc.Bytes(), &meta); err != nil {
			http.Error(w, `{"error":"bad ndjson"}`, http.StatusBadRequest)
			return
		}
		action := meta["index"]
		if !sc.Scan() {
			http.Error(w, `{"error":"missing source"}`, http.StatusBadRequest)
			return
		}
		var src map[string]any
		_ = json.Unmarshal(sc.Bytes(), &src)
		id, _ := action["_id"].(string)
		v, _ := action["version"].(float64)
		version := int64(v)
		status := 0
		if forced := f.itemStatus[id]; len(forced) > 0 {
			status = forced[0]
			f.itemStatus[id] = forced[1:]
		}
		if action["version_type"] != "external" {
			status = http.StatusBadRequest
		}
		item := map[string]any{"_id": id}
		cur, existed := f.docs[id]
		switch {
		case status != 0:
			item["status"] = status
			item["error"] = map[string]any{"type": "forced", "reason": http.StatusText(status)}
		case existed && cur.Version >= version:
			item["status"] = http.StatusConflict
			item["error"] = map[string]any{"type": "version_conflict_engine_exception", "reason": "stale"}
		default:
			f.docs[id] = Doc{Version: version, Source: src}
			item["status"] = map[bool]int{true: 200, false: 201}[existed]
		}
		items = append(items, map[string]any{"index": item})
	}
	_ = json.NewEncoder(w).Encode(map[string]any{"errors": false, "items": items})
}
