// Command indexer consumes catalog.changes and keeps the Elasticsearch "styles" index in step with
// PostgreSQL.
package main

import (
	"context"
	"errors"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/collectors"
	"github.com/prometheus/client_golang/prometheus/promhttp"
	"github.com/segmentio/kafka-go"

	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/es"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/metrics"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/pipeline"
)

func main() {
	log := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	if err := run(ctx, log); err != nil && !errors.Is(err, context.Canceled) {
		log.Error("indexer stopped", "err", err)
		os.Exit(1)
	}
}

func run(ctx context.Context, log *slog.Logger) error {
	brokers := strings.Split(env("KAFKA_BROKERS", "localhost:29092"), ",")
	topic := env("KAFKA_TOPIC", "catalog.changes")
	dlqTopic := env("DLQ_TOPIC", topic+".dlq")
	group := env("KAFKA_GROUP", "drape-indexer")
	partitions := envInt("TOPIC_PARTITIONS", 6)

	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	reg := prometheus.NewRegistry()
	reg.MustRegister(collectors.NewGoCollector(), collectors.NewProcessCollector(collectors.ProcessCollectorOpts{}))
	m := metrics.New(reg)
	var ready atomic.Bool
	mux := http.NewServeMux()
	mux.Handle("/metrics", promhttp.HandlerFor(reg, promhttp.HandlerOpts{}))
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusOK) })
	mux.HandleFunc("/readyz", func(w http.ResponseWriter, _ *http.Request) {
		if ready.Load() {
			w.WriteHeader(http.StatusOK)
			return
		}
		w.WriteHeader(http.StatusServiceUnavailable)
	})
	srv := &http.Server{Addr: env("METRICS_ADDR", ":9100"), Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go func() {
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Error("metrics server", "err", err)
		}
	}()

	esc := es.New(env("ES_URL", "http://localhost:9200"), env("ES_INDEX", "styles"))
	if err := retry(ctx, log, "create index", func() error { return esc.EnsureIndex(ctx) }); err != nil {
		return err
	}
	if err := retry(ctx, log, "create topics", func() error {
		return ensureTopics(brokers[0], []kafka.TopicConfig{
			{Topic: topic, NumPartitions: partitions, ReplicationFactor: 1},
			{Topic: dlqTopic, NumPartitions: 1, ReplicationFactor: 1},
		})
	}); err != nil {
		return err
	}

	reader := kafka.NewReader(kafka.ReaderConfig{
		Brokers:           brokers,
		GroupID:           group,
		Topic:             topic,
		MinBytes:          1,
		MaxBytes:          10 << 20,
		MaxWait:           250 * time.Millisecond,
		CommitInterval:    0, // synchronous commits, after each batch is safely indexed
		StartOffset:       kafka.FirstOffset,
		SessionTimeout:    10 * time.Second,
		RebalanceTimeout:  10 * time.Second,
		HeartbeatInterval: time.Second,
	})
	dlq := &kafka.Writer{
		Addr:         kafka.TCP(brokers...),
		Topic:        dlqTopic,
		RequiredAcks: kafka.RequireAll,
		Balancer:     &kafka.Hash{},
	}
	p := &pipeline.Pipeline{
		Reader:   reader,
		ES:       esc,
		DLQ:      dlq,
		Metrics:  m,
		Log:      log,
		MaxBatch: envInt("BATCH_SIZE", 500),
		MaxWait:  time.Duration(envInt("BATCH_WAIT_MS", 200)) * time.Millisecond,
		Backoff:  pipeline.Backoff{Base: 100 * time.Millisecond, Max: 5 * time.Second},
		Now:      time.Now,
	}
	ready.Store(true)
	log.Info("indexer started", "topic", topic, "group", group, "brokers", brokers)
	err := p.Run(ctx)

	log.Info("shutting down")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = reader.Close() // leaves the group so partitions are reassigned promptly
	_ = dlq.Close()
	_ = srv.Shutdown(shutdownCtx)
	return err
}

func ensureTopics(broker string, topics []kafka.TopicConfig) error {
	conn, err := kafka.Dial("tcp", broker)
	if err != nil {
		return err
	}
	defer conn.Close()
	controller, err := conn.Controller()
	if err != nil {
		return err
	}
	cc, err := kafka.Dial("tcp", net.JoinHostPort(controller.Host, strconv.Itoa(controller.Port)))
	if err != nil {
		return err
	}
	defer cc.Close()
	err = cc.CreateTopics(topics...)
	if err != nil && !errors.Is(err, kafka.TopicAlreadyExists) {
		return err
	}
	return nil
}

func retry(ctx context.Context, log *slog.Logger, what string, f func() error) error {
	backoff := pipeline.Backoff{Base: 200 * time.Millisecond, Max: 5 * time.Second}
	for attempt := 1; ; attempt++ {
		err := f()
		if err == nil {
			return nil
		}
		log.Warn(what+" failed, retrying", "attempt", attempt, "err", err)
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(backoff.Delay(attempt)):
		}
	}
}

func env(k, def string) string {
	if v := os.Getenv(k); v != "" {
		return v
	}
	return def
}

func envInt(k string, def int) int {
	if v, err := strconv.Atoi(os.Getenv(k)); err == nil {
		return v
	}
	return def
}
