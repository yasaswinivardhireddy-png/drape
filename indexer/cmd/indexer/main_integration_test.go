//go:build integration

package main

import (
	"context"
	"encoding/json"
	"fmt"
	"log/slog"
	"math/rand/v2"
	"net/http"
	"os"
	"strings"
	"testing"
	"time"

	"github.com/segmentio/kafka-go"
)

// Runs the real indexer against Kafka and Elasticsearch (CI service containers):
//
//	KAFKA_BROKERS=localhost:9092 ES_URL=http://localhost:9200 go test -tags integration ./cmd/indexer
func TestIndexerAgainstRealKafkaAndElasticsearch(t *testing.T) {
	brokers, esURL := os.Getenv("KAFKA_BROKERS"), os.Getenv("ES_URL")
	if brokers == "" || esURL == "" {
		t.Skip("KAFKA_BROKERS and ES_URL not set")
	}
	suffix := fmt.Sprint(time.Now().UnixNano())
	topic, index := "it.catalog."+suffix, "it-styles-"+suffix
	t.Setenv("KAFKA_TOPIC", topic)
	t.Setenv("KAFKA_GROUP", "it-"+suffix)
	t.Setenv("ES_INDEX", index)
	t.Setenv("METRICS_ADDR", "127.0.0.1:0")
	t.Setenv("TOPIC_PARTITIONS", "3")

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() {
		done <- run(ctx, slog.New(slog.NewTextHandler(testWriter{t}, &slog.HandlerOptions{Level: slog.LevelWarn})))
	}()
	t.Cleanup(func() {
		cancel()
		<-done
	})

	// wait for the indexer to create its topics and index
	waitFor(t, 60*time.Second, "index creation", func() bool {
		resp, err := http.Head(esURL + "/" + index)
		if err == nil {
			resp.Body.Close()
		}
		return err == nil && resp.StatusCode == 200
	})

	const styles, versions = 40, 6
	var msgs []kafka.Message
	for id := 1; id <= styles; id++ {
		for v := 1; v <= versions; v++ {
			msgs = append(msgs, kafka.Message{Key: []byte(fmt.Sprint(id)), Value: upsertJSON(id, v)})
		}
	}
	// out-of-order and duplicate delivery, plus a delete followed by a stale upsert
	rng := rand.New(rand.NewPCG(7, 11))
	rng.Shuffle(len(msgs), func(i, j int) { msgs[i], msgs[j] = msgs[j], msgs[i] })
	msgs = append(msgs, msgs[:50]...)
	msgs = append(msgs,
		kafka.Message{Key: []byte("1"), Value: []byte(`{"eventId":"del","type":"STYLE_DELETED","styleId":1,"version":99,"style":null}`)},
		kafka.Message{Key: []byte("1"), Value: upsertJSON(1, 50)},
		kafka.Message{Key: []byte("poison"), Value: []byte(`{"not":"an event"`)},
	)
	w := &kafka.Writer{Addr: kafka.TCP(strings.Split(brokers, ",")...), Topic: topic, Balancer: &kafka.Hash{}, RequiredAcks: kafka.RequireAll}
	defer w.Close()
	waitFor(t, 60*time.Second, "produce", func() bool { return w.WriteMessages(ctx, msgs...) == nil })

	var lagging []string
	if !poll(90*time.Second, func() bool {
		lagging = lagging[:0]
		for id := 2; id <= styles; id++ {
			if v, _ := docVersion(esURL, index, id); v != versions {
				lagging = append(lagging, fmt.Sprintf("%d@v%d", id, v))
			}
		}
		v, deleted := docVersion(esURL, index, 1)
		if v != 99 || !deleted {
			lagging = append(lagging, fmt.Sprintf("1@v%d deleted=%v", v, deleted))
		}
		return len(lagging) == 0
	}) {
		t.Fatalf("index did not converge; lagging docs: %v", lagging)
	}

	r := kafka.NewReader(kafka.ReaderConfig{Brokers: strings.Split(brokers, ","), Topic: topic + ".dlq", StartOffset: kafka.FirstOffset})
	defer r.Close()
	rctx, rcancel := context.WithTimeout(ctx, 30*time.Second)
	defer rcancel()
	m, err := r.ReadMessage(rctx)
	if err != nil {
		t.Fatalf("no dead letter: %v", err)
	}
	if string(m.Key) != "poison" {
		t.Errorf("unexpected dead letter %q", m.Key)
	}
}

func upsertJSON(id, v int) []byte {
	return []byte(fmt.Sprintf(`{"eventId":"e-%d-%d","type":"STYLE_UPSERTED","styleId":%d,"version":%d,"occurredAt":"2025-01-01T00:00:00Z",
	 "style":{"id":%d,"name":"Linen Shirt %d","brand":"Northloom","category":"Shirts","gender":"Men","mrpPaise":199900,
	 "pricePaise":%d,"version":%d,"skus":[{"skuId":"%d-WHITE-M","size":"M","colour":"White","stock":%d}]}}`,
		id, v, id, v, id, id, 100000+v*100, v, id, v))
}

func docVersion(esURL, index string, id int) (int64, bool) {
	resp, err := http.Get(fmt.Sprintf("%s/%s/_doc/%d", esURL, index, id))
	if err != nil {
		return 0, false
	}
	defer resp.Body.Close()
	var body struct {
		Version int64 `json:"_version"`
		Source  struct {
			Deleted bool `json:"deleted"`
		} `json:"_source"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&body)
	return body.Version, body.Source.Deleted
}

func waitFor(t *testing.T, timeout time.Duration, what string, ok func() bool) {
	t.Helper()
	if !poll(timeout, ok) {
		t.Fatalf("timed out waiting for %s", what)
	}
}

func poll(timeout time.Duration, ok func() bool) bool {
	deadline := time.Now().Add(timeout)
	for !ok() {
		if time.Now().After(deadline) {
			return false
		}
		time.Sleep(250 * time.Millisecond)
	}
	return true
}

// testWriter sends the indexer's log lines to the test log.
type testWriter struct{ t *testing.T }

func (w testWriter) Write(p []byte) (int, error) {
	w.t.Log(strings.TrimRight(string(p), "\n"))
	return len(p), nil
}
