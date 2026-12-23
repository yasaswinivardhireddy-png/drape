// Package metrics holds the indexer's Prometheus collectors.
package metrics

import "github.com/prometheus/client_golang/prometheus"

// Metrics of the indexing pipeline.
type Metrics struct {
	Events        *prometheus.CounterVec
	Batches       prometheus.Counter
	BatchSize     prometheus.Histogram
	BulkSeconds   prometheus.Histogram
	Retries       prometheus.Counter
	DeadLettered  prometheus.Counter
	LagSeconds    prometheus.Gauge
	LastCommitted prometheus.Gauge
}

// New registers the collectors on reg.
func New(reg prometheus.Registerer) *Metrics {
	m := &Metrics{
		Events: prometheus.NewCounterVec(prometheus.CounterOpts{
			Name: "indexer_events_total",
			Help: "Catalog events by result: applied, stale (older than the indexed version), deduped (superseded in the same batch), dead_lettered.",
		}, []string{"result"}),
		Batches: prometheus.NewCounter(prometheus.CounterOpts{
			Name: "indexer_batches_total", Help: "Batches processed and committed.",
		}),
		BatchSize: prometheus.NewHistogram(prometheus.HistogramOpts{
			Name: "indexer_batch_size", Help: "Messages per batch.",
			Buckets: []float64{1, 10, 50, 100, 250, 500, 1000},
		}),
		BulkSeconds: prometheus.NewHistogram(prometheus.HistogramOpts{
			Name: "indexer_bulk_duration_seconds", Help: "Elasticsearch bulk request latency.",
			Buckets: prometheus.ExponentialBuckets(0.005, 2, 12),
		}),
		Retries: prometheus.NewCounter(prometheus.CounterOpts{
			Name: "indexer_retries_total", Help: "Bulk attempts retried after a transient failure.",
		}),
		DeadLettered: prometheus.NewCounter(prometheus.CounterOpts{
			Name: "indexer_dead_lettered_total", Help: "Messages sent to the dead-letter topic.",
		}),
		LagSeconds: prometheus.NewGauge(prometheus.GaugeOpts{
			Name: "indexer_event_lag_seconds", Help: "Time from the catalog change to its indexing, for the last batch.",
		}),
		LastCommitted: prometheus.NewGauge(prometheus.GaugeOpts{
			Name: "indexer_last_commit_timestamp_seconds", Help: "Unix time of the last offset commit.",
		}),
	}
	reg.MustRegister(m.Events, m.Batches, m.BatchSize, m.BulkSeconds, m.Retries, m.DeadLettered, m.LagSeconds,
		m.LastCommitted)
	return m
}
