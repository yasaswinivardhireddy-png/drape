// Package es is a minimal Elasticsearch client: index bootstrap and versioned bulk writes over plain HTTP.
package es

import (
	"bufio"
	"bytes"
	"context"
	_ "embed"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"time"
)

//go:embed styles-mapping.json
var StylesMapping []byte

// Outcome of one bulk item.
type Outcome int

const (
	// Applied: the document now has this version.
	Applied Outcome = iota
	// Stale: the index already has this version or a newer one (external versioning rejected it).
	Stale
	// Retryable: overload or a transient server error; send again later.
	Retryable
	// Rejected: the document itself is bad (mapping error and the like); retrying will not help.
	Rejected
)

func (o Outcome) String() string {
	return [...]string{"applied", "stale", "retryable", "rejected"}[o]
}

// Op is one versioned write.
type Op struct {
	ID      int64
	Version int64
	Doc     any
}

// Result of one Op, in request order.
type Result struct {
	Outcome Outcome
	Status  int
	Error   string
}

// Client talks to one index.
type Client struct {
	BaseURL string
	Index   string
	HTTP    *http.Client
	// Refresh, if set ("true" or "wait_for"), is passed to bulk requests (used by tests).
	Refresh string
}

// New returns a client with sensible timeouts.
func New(baseURL, index string) *Client {
	return &Client{BaseURL: baseURL, Index: index, HTTP: &http.Client{Timeout: 30 * time.Second}}
}

// EnsureIndex creates the index with the embedded mapping unless it already exists.
func (c *Client) EnsureIndex(ctx context.Context) error {
	req, _ := http.NewRequestWithContext(ctx, http.MethodHead, c.BaseURL+"/"+c.Index, nil)
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return err
	}
	resp.Body.Close()
	if resp.StatusCode == http.StatusOK {
		return nil
	}
	req, _ = http.NewRequestWithContext(ctx, http.MethodPut, c.BaseURL+"/"+c.Index, bytes.NewReader(StylesMapping))
	req.Header.Set("Content-Type", "application/json")
	resp, err = c.HTTP.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode == http.StatusOK || bytes.Contains(body, []byte("resource_already_exists_exception")) {
		return nil
	}
	return fmt.Errorf("create index %s: %d %s", c.Index, resp.StatusCode, body)
}

// Bulk writes ops with external versioning: a write only lands if its version is higher than the stored
// one, so duplicates and out-of-order deliveries can never move a document backwards.
//
// An error means the request as a whole failed (network, 5xx, 429) and nothing can be assumed; otherwise
// there is one Result per op.
func (c *Client) Bulk(ctx context.Context, ops []Op) ([]Result, error) {
	if len(ops) == 0 {
		return nil, nil
	}
	var buf bytes.Buffer
	w := bufio.NewWriter(&buf)
	enc := json.NewEncoder(w)
	for _, op := range ops {
		meta := map[string]any{"index": map[string]any{
			"_index": c.Index, "_id": strconv.FormatInt(op.ID, 10),
			"version": op.Version, "version_type": "external",
		}}
		if err := enc.Encode(meta); err != nil {
			return nil, err
		}
		if err := enc.Encode(op.Doc); err != nil {
			return nil, err
		}
	}
	if err := w.Flush(); err != nil {
		return nil, err
	}
	url := c.BaseURL + "/_bulk"
	if c.Refresh != "" {
		url += "?refresh=" + c.Refresh
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, url, &buf)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/x-ndjson")
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return nil, &RequestError{Err: err}
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, &RequestError{Err: err}
	}
	if resp.StatusCode == http.StatusTooManyRequests || resp.StatusCode >= 500 {
		return nil, &RequestError{Status: resp.StatusCode, Err: fmt.Errorf("bulk: %d %s", resp.StatusCode, trim(body))}
	}
	if resp.StatusCode != http.StatusOK {
		return nil, &RequestError{Status: resp.StatusCode, Permanent: true,
			Err: fmt.Errorf("bulk: %d %s", resp.StatusCode, trim(body))}
	}
	var parsed struct {
		Items []map[string]struct {
			Status int `json:"status"`
			Error  *struct {
				Type   string `json:"type"`
				Reason string `json:"reason"`
			} `json:"error"`
		} `json:"items"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil {
		return nil, &RequestError{Err: fmt.Errorf("bulk response: %w", err)}
	}
	if len(parsed.Items) != len(ops) {
		return nil, &RequestError{Err: fmt.Errorf("bulk response has %d items for %d ops", len(parsed.Items), len(ops))}
	}
	out := make([]Result, len(ops))
	for i, item := range parsed.Items {
		for _, r := range item { // a single key: the action name
			res := Result{Status: r.Status}
			if r.Error != nil {
				res.Error = r.Error.Type + ": " + r.Error.Reason
			}
			res.Outcome = classify(r.Status)
			out[i] = res
		}
	}
	return out, nil
}

func classify(status int) Outcome {
	switch {
	case status >= 200 && status < 300:
		return Applied
	case status == http.StatusConflict:
		return Stale
	case status == http.StatusTooManyRequests || status >= 500:
		return Retryable
	default:
		return Rejected
	}
}

// RequestError is a failure of the whole bulk request.
type RequestError struct {
	Status    int
	Permanent bool
	Err       error
}

func (e *RequestError) Error() string { return e.Err.Error() }
func (e *RequestError) Unwrap() error { return e.Err }

func trim(b []byte) string {
	if len(b) > 300 {
		return string(b[:300]) + "..."
	}
	return string(b)
}
