// Package event decodes catalog change events and turns them into search documents.
package event

import (
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"time"
)

// Type of a catalog change.
type Type string

const (
	StyleUpserted Type = "STYLE_UPSERTED"
	StyleDeleted  Type = "STYLE_DELETED"
)

// CatalogEvent is the JSON the API's outbox relay publishes to catalog.changes. It is a state-transfer
// event: upserts carry the whole style at Version, so applying the newest version is always enough.
type CatalogEvent struct {
	EventID    string    `json:"eventId"`
	Type       Type      `json:"type"`
	StyleID    int64     `json:"styleId"`
	Version    int64     `json:"version"`
	OccurredAt time.Time `json:"occurredAt"`
	Style      *Style    `json:"style"`
}

// Style mirrors the API's style snapshot. Money is in paise.
type Style struct {
	ID          int64             `json:"id"`
	Name        string            `json:"name"`
	Brand       string            `json:"brand"`
	Category    string            `json:"category"`
	Gender      string            `json:"gender"`
	Description string            `json:"description"`
	MrpPaise    int64             `json:"mrpPaise"`
	PricePaise  int64             `json:"pricePaise"`
	Attributes  map[string]string `json:"attributes"`
	Popularity  int               `json:"popularity"`
	Version     int64             `json:"version"`
	CreatedAt   time.Time         `json:"createdAt"`
	UpdatedAt   time.Time         `json:"updatedAt"`
	Skus        []Sku             `json:"skus"`
}

// Sku is one size/colour of a style.
type Sku struct {
	SkuID  string `json:"skuId"`
	Size   string `json:"size"`
	Colour string `json:"colour"`
	Stock  int    `json:"stock"`
}

// ErrInvalid marks an event that can never be indexed (a poison message).
var ErrInvalid = errors.New("invalid catalog event")

// Decode parses and validates one Kafka message value.
func Decode(b []byte) (CatalogEvent, error) {
	var e CatalogEvent
	if err := json.Unmarshal(b, &e); err != nil {
		return e, fmt.Errorf("%w: %v", ErrInvalid, err)
	}
	if e.StyleID <= 0 || e.Version <= 0 {
		return e, fmt.Errorf("%w: missing styleId or version", ErrInvalid)
	}
	switch e.Type {
	case StyleUpserted:
		if e.Style == nil {
			return e, fmt.Errorf("%w: upsert without style", ErrInvalid)
		}
		if e.Style.ID != e.StyleID || e.Style.Version != e.Version {
			return e, fmt.Errorf("%w: style snapshot does not match the event", ErrInvalid)
		}
		if e.Style.MrpPaise <= 0 || e.Style.PricePaise < 0 || e.Style.PricePaise > e.Style.MrpPaise {
			return e, fmt.Errorf("%w: bad prices", ErrInvalid)
		}
	case StyleDeleted:
	default:
		return e, fmt.Errorf("%w: unknown type %q", ErrInvalid, e.Type)
	}
	return e, nil
}

// Doc is the search document for a style (see internal/es/styles-mapping.json).
type Doc struct {
	StyleID     int64             `json:"style_id"`
	Version     int64             `json:"version"`
	Deleted     bool              `json:"deleted"`
	Name        string            `json:"name,omitempty"`
	Brand       string            `json:"brand,omitempty"`
	Category    string            `json:"category,omitempty"`
	Gender      string            `json:"gender,omitempty"`
	Description string            `json:"description,omitempty"`
	Mrp         int64             `json:"mrp,omitempty"`
	Price       int64             `json:"price,omitempty"`
	DiscountPct int               `json:"discount_pct"`
	Popularity  int               `json:"popularity"`
	CreatedAt   *time.Time        `json:"created_at,omitempty"`
	UpdatedAt   *time.Time        `json:"updated_at,omitempty"`
	InStock     bool              `json:"in_stock"`
	Colours     []string          `json:"colours"`
	Sizes       []string          `json:"sizes"`
	Attributes  map[string]string `json:"attributes,omitempty"`
	Skus        []DocSku          `json:"skus"`
}

// DocSku is an in-stock SKU. Only in-stock SKUs are indexed, so size/colour filters mean "available".
type DocSku struct {
	SkuID  string `json:"sku_id"`
	Size   string `json:"size"`
	Colour string `json:"colour"`
	Stock  int    `json:"stock"`
}

// ToDoc builds the document for an event. A delete becomes a tombstone that keeps its version, so an
// older upsert arriving later is rejected by external versioning instead of resurrecting the style.
func ToDoc(e CatalogEvent) Doc {
	if e.Type == StyleDeleted {
		return Doc{StyleID: e.StyleID, Version: e.Version, Deleted: true, Colours: []string{}, Sizes: []string{},
			Skus: []DocSku{}}
	}
	s := e.Style
	d := Doc{
		StyleID: s.ID, Version: s.Version, Name: s.Name, Brand: s.Brand, Category: s.Category,
		Gender: s.Gender, Description: s.Description, Mrp: s.MrpPaise, Price: s.PricePaise,
		DiscountPct: int((s.MrpPaise - s.PricePaise) * 100 / s.MrpPaise), Popularity: s.Popularity,
		Attributes: s.Attributes, Skus: []DocSku{},
	}
	if !s.CreatedAt.IsZero() {
		t := s.CreatedAt
		d.CreatedAt = &t
	}
	if !s.UpdatedAt.IsZero() {
		t := s.UpdatedAt
		d.UpdatedAt = &t
	}
	colours := map[string]bool{}
	sizes := map[string]bool{}
	for _, k := range s.Skus {
		colours[k.Colour] = true
		if k.Stock > 0 {
			sizes[k.Size] = true
			d.Skus = append(d.Skus, DocSku{SkuID: k.SkuID, Size: k.Size, Colour: k.Colour, Stock: k.Stock})
		}
	}
	d.InStock = len(d.Skus) > 0
	d.Colours = keys(colours)
	d.Sizes = keys(sizes)
	return d
}

func keys(m map[string]bool) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
