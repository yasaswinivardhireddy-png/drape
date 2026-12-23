// Package pipeline moves catalog events from Kafka into Elasticsearch.
//
// Delivery is at-least-once: offsets are committed only after every message of a batch is either in the
// index (or already superseded there) or in the dead-letter topic. Redelivered and out-of-order events are
// harmless because every write carries the style version and Elasticsearch external versioning drops any
// write that is not newer than what is stored.
package pipeline

import (
	"context"
	"errors"
	"log/slog"
	"math/rand/v2"
	"sort"
	"strconv"
	"time"

	"github.com/segmentio/kafka-go"

	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/es"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/event"
	"github.com/yasaswinivardhireddy-png/drape/indexer/internal/metrics"
)

// Reader is the consumer side of Kafka (kafka.Reader satisfies it).
type Reader interface {
	FetchMessage(ctx context.Context) (kafka.Message, error)
	CommitMessages(ctx context.Context, msgs ...kafka.Message) error
}

// Writer publishes to the dead-letter topic (kafka.Writer satisfies it).
type Writer interface {
	WriteMessages(ctx context.Context, msgs ...kafka.Message) error
}

// Bulker writes versioned documents (es.Client satisfies it).
type Bulker interface {
	Bulk(ctx context.Context, ops []es.Op) ([]es.Result, error)
}

// Backoff is capped exponential backoff with full jitter.
type Backoff struct {
	Base time.Duration
	Max  time.Duration
}

// Delay before retry number attempt (1-based).
func (b Backoff) Delay(attempt int) time.Duration {
	d := b.Base << min(attempt-1, 20)
	if d > b.Max || d <= 0 {
		d = b.Max
	}
	return time.Duration(rand.Int64N(int64(d)) + 1)
}

// Pipeline is one consumer loop. It is not safe for concurrent use; run one per consumer-group member.
type Pipeline struct {
	Reader   Reader
	ES       Bulker
	DLQ      Writer
	Metrics  *metrics.Metrics
	Log      *slog.Logger
	MaxBatch int
	MaxWait  time.Duration
	Backoff  Backoff
	Now      func() time.Time
}

// Run consumes until ctx is cancelled. The batch in flight at shutdown is not committed and will be
// redelivered to whichever member owns the partition next.
func (p *Pipeline) Run(ctx context.Context) error {
	for {
		batch, err := p.fetch(ctx)
		if ctx.Err() != nil {
			return nil
		}
		if err != nil {
			p.Log.Warn("fetch failed", "err", err)
			if !p.sleep(ctx, p.Backoff.Delay(3)) {
				return nil
			}
			continue
		}
		if err := p.Process(ctx, batch); err != nil {
			if ctx.Err() != nil {
				return nil
			}
			p.Log.Error("batch failed", "err", err)
			continue
		}
		// commit even if shutdown began while the batch was finishing: the work is done
		cctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), 10*time.Second)
		err = p.commit(cctx, batch)
		cancel()
		if err != nil {
			p.Log.Warn("commit failed; batch will be redelivered", "err", err)
		}
		if ctx.Err() != nil {
			return nil
		}
	}
}

// fetch blocks for the first message, then gathers more for up to MaxWait or MaxBatch messages.
func (p *Pipeline) fetch(ctx context.Context) ([]kafka.Message, error) {
	first, err := p.Reader.FetchMessage(ctx)
	if err != nil {
		return nil, err
	}
	batch := []kafka.Message{first}
	wctx, cancel := context.WithTimeout(ctx, p.MaxWait)
	defer cancel()
	for len(batch) < p.MaxBatch {
		m, err := p.Reader.FetchMessage(wctx)
		if err != nil {
			break // waited long enough (or shutting down): process what we have
		}
		batch = append(batch, m)
	}
	return batch, nil
}

func (p *Pipeline) commit(ctx context.Context, batch []kafka.Message) error {
	for attempt := 1; ; attempt++ {
		err := p.Reader.CommitMessages(ctx, batch...)
		if err == nil {
			p.Metrics.Batches.Inc()
			p.Metrics.LastCommitted.Set(float64(p.Now().Unix()))
			return nil
		}
		if attempt == 5 || !p.sleep(ctx, p.Backoff.Delay(attempt)) {
			return err
		}
	}
}

type deadLetter struct {
	msg    kafka.Message
	reason string
}

// Process indexes one batch. It returns nil only when every message is accounted for (indexed, stale,
// superseded or dead-lettered), and an error if ctx ended first.
func (p *Pipeline) Process(ctx context.Context, batch []kafka.Message) error {
	p.Metrics.BatchSize.Observe(float64(len(batch)))
	var dead []deadLetter
	latest := map[int64]event.CatalogEvent{}
	source := map[int64]kafka.Message{}
	for _, m := range batch {
		e, err := event.Decode(m.Value)
		if err != nil {
			dead = append(dead, deadLetter{m, err.Error()})
			continue
		}
		if cur, ok := latest[e.StyleID]; ok {
			p.Metrics.Events.WithLabelValues("deduped").Inc()
			if cur.Version >= e.Version {
				continue
			}
		}
		latest[e.StyleID] = e
		source[e.StyleID] = m
	}

	ops := make([]es.Op, 0, len(latest))
	var oldest time.Time
	for id, e := range latest {
		ops = append(ops, es.Op{ID: id, Version: e.Version, Doc: event.ToDoc(e)})
		if oldest.IsZero() || e.OccurredAt.Before(oldest) {
			oldest = e.OccurredAt
		}
	}
	sort.Slice(ops, func(i, j int) bool { return ops[i].ID < ops[j].ID })

	for attempt := 1; len(ops) > 0; attempt++ {
		start := time.Now()
		results, err := p.ES.Bulk(ctx, ops)
		p.Metrics.BulkSeconds.Observe(time.Since(start).Seconds())
		if err != nil {
			var re *es.RequestError
			if errors.As(err, &re) && re.Permanent {
				for _, op := range ops {
					dead = append(dead, deadLetter{source[op.ID], err.Error()})
				}
				break
			}
			p.Metrics.Retries.Inc()
			p.Log.Warn("bulk failed, retrying", "attempt", attempt, "ops", len(ops), "err", err)
			if !p.sleep(ctx, p.Backoff.Delay(attempt)) {
				return ctx.Err()
			}
			continue
		}
		var retry []es.Op
		for i, r := range results {
			switch r.Outcome {
			case es.Applied:
				p.Metrics.Events.WithLabelValues("applied").Inc()
			case es.Stale:
				p.Metrics.Events.WithLabelValues("stale").Inc()
			case es.Retryable:
				retry = append(retry, ops[i])
			case es.Rejected:
				dead = append(dead, deadLetter{source[ops[i].ID], r.Error})
			}
		}
		ops = retry
		if len(ops) > 0 {
			p.Metrics.Retries.Inc()
			if !p.sleep(ctx, p.Backoff.Delay(attempt)) {
				return ctx.Err()
			}
		}
	}
	if !oldest.IsZero() {
		p.Metrics.LagSeconds.Set(p.Now().Sub(oldest).Seconds())
	}
	return p.deadLetter(ctx, dead)
}

func (p *Pipeline) deadLetter(ctx context.Context, dead []deadLetter) error {
	if len(dead) == 0 {
		return nil
	}
	msgs := make([]kafka.Message, len(dead))
	for i, d := range dead {
		p.Log.Warn("dead-lettering message", "partition", d.msg.Partition, "offset", d.msg.Offset, "reason", d.reason)
		msgs[i] = kafka.Message{
			Key:   d.msg.Key,
			Value: d.msg.Value,
			Headers: []kafka.Header{
				{Key: "x-error", Value: []byte(d.reason)},
				{Key: "x-source-topic", Value: []byte(d.msg.Topic)},
				{Key: "x-source-partition", Value: []byte(strconv.Itoa(d.msg.Partition))},
				{Key: "x-source-offset", Value: []byte(strconv.FormatInt(d.msg.Offset, 10))},
			},
		}
	}
	for attempt := 1; ; attempt++ {
		err := p.DLQ.WriteMessages(ctx, msgs...)
		if err == nil {
			p.Metrics.DeadLettered.Add(float64(len(msgs)))
			p.Metrics.Events.WithLabelValues("dead_lettered").Add(float64(len(msgs)))
			return nil
		}
		p.Log.Warn("dead-letter write failed, retrying", "attempt", attempt, "err", err)
		if !p.sleep(ctx, p.Backoff.Delay(attempt)) {
			return ctx.Err()
		}
	}
}

func (p *Pipeline) sleep(ctx context.Context, d time.Duration) bool {
	t := time.NewTimer(d)
	defer t.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-t.C:
		return true
	}
}
