package event

import (
	"errors"
	"strings"
	"testing"
)

const upsert = `{"eventId":"e1","type":"STYLE_UPSERTED","styleId":7,"version":3,"occurredAt":"2025-01-02T03:04:05.123Z",
 "style":{"id":7,"name":"Slim Fit Jeans","brand":"Denimora","category":"Jeans","gender":"Men","description":"d",
  "mrpPaise":299900,"pricePaise":179900,"attributes":{"fabric":"Denim"},"popularity":12,"version":3,
  "createdAt":"2025-01-01T00:00:00Z","updatedAt":"2025-01-02T03:04:05Z",
  "skus":[{"skuId":"7-BLUE-32","styleId":7,"size":"32","colour":"Blue","stock":4},
          {"skuId":"7-BLUE-34","styleId":7,"size":"34","colour":"Blue","stock":0},
          {"skuId":"7-BLACK-30","styleId":7,"size":"30","colour":"Black","stock":1}]}}`

func TestDecodeAndToDoc(t *testing.T) {
	e, err := Decode([]byte(upsert))
	if err != nil {
		t.Fatal(err)
	}
	d := ToDoc(e)
	if d.StyleID != 7 || d.Version != 3 || d.Deleted {
		t.Fatalf("bad identity: %+v", d)
	}
	if d.DiscountPct != 40 {
		t.Errorf("discount = %d, want 40 (floor of 40.01)", d.DiscountPct)
	}
	if got := strings.Join(d.Sizes, ","); got != "30,32" {
		t.Errorf("sizes = %s, want only in-stock sizes 30,32", got)
	}
	if got := strings.Join(d.Colours, ","); got != "Black,Blue" {
		t.Errorf("colours = %s", got)
	}
	if len(d.Skus) != 2 || !d.InStock {
		t.Errorf("want 2 in-stock skus, got %+v", d.Skus)
	}
	if d.CreatedAt == nil || d.CreatedAt.Year() != 2025 {
		t.Errorf("created_at not carried")
	}
}

func TestOutOfStockStyle(t *testing.T) {
	e, _ := Decode([]byte(strings.ReplaceAll(strings.ReplaceAll(upsert, `"stock":4`, `"stock":0`), `"stock":1`, `"stock":0`)))
	d := ToDoc(e)
	if d.InStock || len(d.Sizes) != 0 || len(d.Skus) != 0 {
		t.Fatalf("expected nothing in stock: %+v", d)
	}
	if len(d.Colours) != 2 {
		t.Errorf("colours should still be listed")
	}
}

func TestDeleteIsATombstone(t *testing.T) {
	e, err := Decode([]byte(`{"eventId":"e2","type":"STYLE_DELETED","styleId":7,"version":9,"style":null}`))
	if err != nil {
		t.Fatal(err)
	}
	d := ToDoc(e)
	if !d.Deleted || d.Version != 9 || d.InStock {
		t.Fatalf("bad tombstone %+v", d)
	}
}

func TestPoisonMessages(t *testing.T) {
	cases := map[string]string{
		"not json":         `{"eventId":`,
		"no version":       `{"type":"STYLE_DELETED","styleId":7}`,
		"no style id":      `{"type":"STYLE_DELETED","version":2}`,
		"unknown type":     `{"type":"STYLE_RENAMED","styleId":7,"version":2}`,
		"upsert no style":  `{"type":"STYLE_UPSERTED","styleId":7,"version":2}`,
		"snapshot id diff": strings.Replace(upsert, `"styleId":7`, `"styleId":8`, 1),
		"snapshot version": strings.Replace(upsert, `"version":3,"occurredAt"`, `"version":4,"occurredAt"`, 1),
		"price above mrp":  strings.Replace(upsert, `"pricePaise":179900`, `"pricePaise":399900`, 1),
	}
	for name, body := range cases {
		t.Run(name, func(t *testing.T) {
			if _, err := Decode([]byte(body)); !errors.Is(err, ErrInvalid) {
				t.Fatalf("want ErrInvalid, got %v", err)
			}
		})
	}
}
