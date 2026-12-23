package pipeline

import (
	"context"
	"fmt"
	"io"
	"log/slog"
	"math/rand/v2"
	"net/http"
	"sync"
	"testing"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/testutil"
	"github.com/segmentio/kafka-go"

	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/es"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/es/estest"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/metrics"
)

// fakeReader serves queued messages and records commits.
type fakeReader struct {
	mu        sync.Mutex
	queue     []kafka.Message
	committed []kafka.Message
	commitErr error
}

func (r *fakeReader) FetchMessage(ctx context.Context) (kafka.Message, error) {
	for {
		r.mu.Lock()
		if len(r.queue) > 0 {
			m := r.queue[0]
			r.queue = r.queue[1:]
			r.mu.Unlock()
			return m, nil
		}
		r.mu.Unlock()
		select {
		case <-ctx.Done():
			return kafka.Message{}, ctx.Err()
		case <-time.After(time.Millisecond):
		}
	}
}

func (r *fakeReader) CommitMessages(_ context.Context, msgs ...kafka.Message) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.commitErr != nil {
		return r.commitErr
	}
	r.committed = append(r.committed, msgs...)
	return nil
}

func (r *fakeReader) commits() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.committed)
}

type fakeDLQ struct {
	mu   sync.Mutex
	msgs []kafka.Message
	fail int
}

func (w *fakeDLQ) WriteMessages(_ context.Context, msgs ...kafka.Message) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.fail > 0 {
		w.fail--
		return fmt.Errorf("broker down")
	}
	w.msgs = append(w.msgs, msgs...)
	return nil
}

func upsert(id, version int64, price int64) kafka.Message {
	v := fmt.Sprintf(`{"eventId":"e-%d-%d","type":"STYLE_UPSERTED","styleId":%d,"version":%d,"occurredAt":"2025-01-01T00:00:00Z",
	 "style":{"id":%d,"name":"Tee %d","brand":"Northloom","category":"T-Shirts","gender":"Men","mrpPaise":99900,
	 "pricePaise":%d,"version":%d,"skus":[{"skuId":"%d-BLACK-M","size":"M","colour":"Black","stock":3}]}}`,
		id, version, id, version, id, id, price, version, id)
	return kafka.Message{Topic: "catalog.changes", Key: []byte(fmt.Sprint(id)), Value: []byte(v)}
}

func deleted(id, version int64) kafka.Message {
	v := fmt.Sprintf(`{"eventId":"d","type":"STYLE_DELETED","styleId":%d,"version":%d,"style":null}`, id, version)
	return kafka.Message{Topic: "catalog.changes", Key: []byte(fmt.Sprint(id)), Value: []byte(v)}
}

type harness struct {
	p      *Pipeline
	es     *estest.Fake
	reader *fakeReader
	dlq    *fakeDLQ
	m      *metrics.Metrics
}

func newHarness(t *testing.T) *harness {
	t.Helper()
	f := estest.New()
	t.Cleanup(f.Close)
	h := &harness{es: f, reader: &fakeReader{}, dlq: &fakeDLQ{}, m: metrics.New(prometheus.NewRegistry())}
	h.p = &Pipeline{
		Reader: h.reader, ES: es.New(f.URL, "styles"), DLQ: h.dlq, Metrics: h.m,
		Log:      slog.New(slog.NewTextHandler(io.Discard, nil)),
		MaxBatch: 100, MaxWait: 5 * time.Millisecond,
		Backoff: Backoff{Base: time.Millisecond, Max: 5 * time.Millisecond},
		Now:     time.Now,
	}
	return h
}

func (h *harness) version(t *testing.T, id string) int64 {
	t.Helper()
	d, ok := h.es.Get(id)
	if !ok {
		t.Fatalf("doc %s missing", id)
	}
	return d.Version
}

func (h *harness) events(result string) float64 {
	return testutil.ToFloat64(h.m.Events.WithLabelValues(result))
}

func TestBatchKeepsOnlyTheNewestVersionPerStyle(t *testing.T) {
	h := newHarness(t)
	err := h.p.Process(context.Background(), []kafka.Message{upsert(1, 1, 500), upsert(1, 3, 300), upsert(1, 2, 400), upsert(2, 1, 100)})
	if err != nil {
		t.Fatal(err)
	}
	if v := h.version(t, "1"); v != 3 {
		t.Fatalf("style 1 at v%d, want 3", v)
	}
	if d, _ := h.es.Get("1"); d.Source["price"].(float64) != 300 {
		t.Errorf("price from wrong version: %v", d.Source["price"])
	}
	if h.events("deduped") != 2 || h.events("applied") != 2 {
		t.Errorf("deduped=%v applied=%v", h.events("deduped"), h.events("applied"))
	}
}

func TestOutOfOrderAndDuplicateBatchesNeverRegress(t *testing.T) {
	h := newHarness(t)
	ctx := context.Background()
	must(t, h.p.Process(ctx, []kafka.Message{upsert(1, 5, 500)}))
	must(t, h.p.Process(ctx, []kafka.Message{upsert(1, 4, 400), upsert(1, 5, 999)}))
	if v := h.version(t, "1"); v != 5 {
		t.Fatalf("regressed to v%d", v)
	}
	if d, _ := h.es.Get("1"); d.Source["price"].(float64) != 500 {
		t.Errorf("duplicate version overwrote the document")
	}
	if h.events("stale") != 1 {
		t.Errorf("stale = %v", h.events("stale"))
	}
}

func TestDeleteTombstoneBlocksLateUpserts(t *testing.T) {
	h := newHarness(t)
	ctx := context.Background()
	must(t, h.p.Process(ctx, []kafka.Message{upsert(1, 1, 100), deleted(1, 2)}))
	must(t, h.p.Process(ctx, []kafka.Message{upsert(1, 1, 100)}))
	d, _ := h.es.Get("1")
	if d.Version != 2 || d.Source["deleted"] != true {
		t.Fatalf("late upsert resurrected a deleted style: %+v", d)
	}
}

func TestTransientFailuresAreRetriedUntilTheyClear(t *testing.T) {
	h := newHarness(t)
	h.es.FailRequests(3, http.StatusServiceUnavailable)
	h.es.FailItem("2", http.StatusTooManyRequests, http.StatusTooManyRequests)
	must(t, h.p.Process(context.Background(), []kafka.Message{upsert(1, 1, 1), upsert(2, 1, 1)}))
	h.version(t, "1")
	h.version(t, "2")
	if r := testutil.ToFloat64(h.m.Retries); r < 5 {
		t.Errorf("retries = %v, want >= 5", r)
	}
	if len(h.dlq.msgs) != 0 {
		t.Error("nothing should be dead-lettered")
	}
}

func TestPoisonMessagesGoToTheDeadLetterTopic(t *testing.T) {
	h := newHarness(t)
	h.dlq.fail = 2 // the DLQ itself is briefly unavailable
	h.es.FailItem("3", http.StatusBadRequest)
	bad := kafka.Message{Topic: "catalog.changes", Partition: 4, Offset: 77, Value: []byte("{oops")}
	must(t, h.p.Process(context.Background(), []kafka.Message{upsert(1, 1, 1), bad, upsert(3, 1, 1)}))
	if len(h.dlq.msgs) != 2 {
		t.Fatalf("dead-lettered %d, want 2", len(h.dlq.msgs))
	}
	headers := map[string]string{}
	for _, hd := range h.dlq.msgs[0].Headers {
		headers[hd.Key] = string(hd.Value)
	}
	if headers["x-source-offset"] != "77" || headers["x-source-partition"] != "4" || headers["x-error"] == "" {
		t.Errorf("headers = %v", headers)
	}
	h.version(t, "1")
	if testutil.ToFloat64(h.m.DeadLettered) != 2 {
		t.Error("dead-letter metric")
	}
}

func TestPermanentBulkFailureDeadLettersTheBatch(t *testing.T) {
	h := newHarness(t)
	h.es.FailRequests(1, http.StatusBadRequest)
	must(t, h.p.Process(context.Background(), []kafka.Message{upsert(1, 1, 1)}))
	if len(h.dlq.msgs) != 1 {
		t.Fatalf("want the message dead-lettered")
	}
}

func TestShutdownDuringRetryDoesNotCommit(t *testing.T) {
	h := newHarness(t)
	h.es.FailRequests(1_000_000, http.StatusServiceUnavailable)
	h.reader.queue = []kafka.Message{upsert(1, 1, 1)}
	ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer cancel()
	if err := h.p.Run(ctx); err != nil {
		t.Fatal(err)
	}
	if h.reader.commits() != 0 {
		t.Fatal("committed a batch that was never indexed")
	}
}

func TestRunIndexesAndCommitsEverything(t *testing.T) {
	h := newHarness(t)
	rng := rand.New(rand.NewPCG(1, 2))
	const styles, versions = 50, 8
	var msgs []kafka.Message
	for id := int64(1); id <= styles; id++ {
		for v := int64(1); v <= versions; v++ {
			msgs = append(msgs, upsert(id, v, v*100))
		}
	}
	// shuffle and duplicate: simulates rebalances and redeliveries
	rng.Shuffle(len(msgs), func(i, j int) { msgs[i], msgs[j] = msgs[j], msgs[i] })
	msgs = append(msgs, msgs[:100]...)
	h.reader.queue = msgs
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error)
	go func() { done <- h.p.Run(ctx) }()
	deadline := time.Now().Add(5 * time.Second)
	for h.reader.commits() < len(msgs) && time.Now().Before(deadline) {
		time.Sleep(5 * time.Millisecond)
	}
	cancel()
	must(t, <-done)
	if h.reader.commits() != len(msgs) {
		t.Fatalf("committed %d of %d", h.reader.commits(), len(msgs))
	}
	for id := 1; id <= styles; id++ {
		if v := h.version(t, fmt.Sprint(id)); v != versions {
			t.Fatalf("style %d at v%d, want v%d", id, v, versions)
		}
	}
}

func TestBackoffIsBoundedAndJittered(t *testing.T) {
	b := Backoff{Base: 100 * time.Millisecond, Max: time.Second}
	seen := map[time.Duration]bool{}
	for attempt := 1; attempt < 70; attempt++ {
		d := b.Delay(attempt)
		if d <= 0 || d > time.Second {
			t.Fatalf("attempt %d: %v out of range", attempt, d)
		}
		seen[d] = true
	}
	if len(seen) < 10 {
		t.Error("no jitter")
	}
}

func must(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}
