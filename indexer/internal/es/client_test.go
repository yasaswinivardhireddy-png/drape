package es_test

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"testing"

	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/es"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/es/estest"
)

func doc(v int64) map[string]any { return map[string]any{"version": v} }

func TestMappingIsValidAndStrict(t *testing.T) {
	var m struct {
		Mappings struct {
			Dynamic    string                    `json:"dynamic"`
			Properties map[string]map[string]any `json:"properties"`
		} `json:"mappings"`
	}
	if err := json.Unmarshal(es.StylesMapping, &m); err != nil {
		t.Fatal(err)
	}
	if m.Mappings.Dynamic != "strict" {
		t.Error("mapping should be strict")
	}
	if m.Mappings.Properties["skus"]["type"] != "nested" {
		t.Error("skus must be nested so size and colour match on the same SKU")
	}
}

func TestEnsureIndexCreatesOnce(t *testing.T) {
	f := estest.New()
	defer f.Close()
	c := es.New(f.URL, "styles")
	for i := 0; i < 2; i++ {
		if err := c.EnsureIndex(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	if string(f.Mapping()) != string(es.StylesMapping) {
		t.Error("index not created with the embedded mapping")
	}
}

func TestExternalVersioningNeverGoesBackwards(t *testing.T) {
	f := estest.New()
	defer f.Close()
	c := es.New(f.URL, "styles")
	ctx := context.Background()

	res, err := c.Bulk(ctx, []es.Op{{ID: 1, Version: 5, Doc: doc(5)}, {ID: 2, Version: 1, Doc: doc(1)}})
	if err != nil {
		t.Fatal(err)
	}
	if res[0].Outcome != es.Applied || res[1].Outcome != es.Applied {
		t.Fatalf("first writes should apply: %+v", res)
	}
	// a late v3 and a duplicate v5 are both stale; v6 applies
	res, err = c.Bulk(ctx, []es.Op{{ID: 1, Version: 3, Doc: doc(3)}, {ID: 1, Version: 5, Doc: doc(5)}, {ID: 2, Version: 6, Doc: doc(6)}})
	if err != nil {
		t.Fatal(err)
	}
	want := []es.Outcome{es.Stale, es.Stale, es.Applied}
	for i, r := range res {
		if r.Outcome != want[i] {
			t.Errorf("item %d: got %v want %v", i, r.Outcome, want[i])
		}
	}
	if d, _ := f.Get("1"); d.Version != 5 {
		t.Errorf("doc 1 regressed to v%d", d.Version)
	}
}

func TestItemClassification(t *testing.T) {
	f := estest.New()
	defer f.Close()
	f.FailItem("1", http.StatusTooManyRequests)
	f.FailItem("2", http.StatusBadRequest)
	f.FailItem("3", http.StatusServiceUnavailable)
	c := es.New(f.URL, "styles")
	res, err := c.Bulk(context.Background(), []es.Op{{ID: 1, Version: 1, Doc: doc(1)}, {ID: 2, Version: 1, Doc: doc(1)}, {ID: 3, Version: 1, Doc: doc(1)}})
	if err != nil {
		t.Fatal(err)
	}
	want := []es.Outcome{es.Retryable, es.Rejected, es.Retryable}
	for i, r := range res {
		if r.Outcome != want[i] {
			t.Errorf("item %d: got %v want %v", i, r.Outcome, want[i])
		}
	}
	if res[1].Error == "" {
		t.Error("error reason not captured")
	}
}

func TestWholeRequestFailures(t *testing.T) {
	f := estest.New()
	defer f.Close()
	c := es.New(f.URL, "styles")
	for _, tc := range []struct {
		status    int
		permanent bool
	}{{http.StatusServiceUnavailable, false}, {http.StatusTooManyRequests, false}, {http.StatusBadRequest, true}} {
		f.FailRequests(1, tc.status)
		_, err := c.Bulk(context.Background(), []es.Op{{ID: 1, Version: 1, Doc: doc(1)}})
		var re *es.RequestError
		if !errors.As(err, &re) || re.Permanent != tc.permanent || re.Status != tc.status {
			t.Errorf("status %d: got %v", tc.status, err)
		}
	}
}

func TestUnreachableIsTransient(t *testing.T) {
	c := es.New("http://127.0.0.1:1", "styles")
	_, err := c.Bulk(context.Background(), []es.Op{{ID: 1, Version: 1, Doc: doc(1)}})
	var re *es.RequestError
	if !errors.As(err, &re) || re.Permanent {
		t.Fatalf("want transient RequestError, got %v", err)
	}
}
