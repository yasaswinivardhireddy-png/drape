#!/usr/bin/env python3
"""Generates a synthetic fashion catalog and loads it through the API (POST /v1/admin/styles/batch).

Every style goes through the normal write path: PostgreSQL rows + outbox events in one transaction, relayed to
Kafka and indexed into Elasticsearch by the Go indexer. Deterministic for a given --seed.

    python scripts/seed_catalog.py --styles 100000
"""
import argparse
import random
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone

from drape_http import post_json, write_result

BRANDS = [
    "Northloom", "Denimora", "Urbanic Lane", "Kavya", "Saffron Thread", "Indigo Field", "Mulberry & Co",
    "Tealbird", "Rangoli", "Cotton Republic", "Hemline", "Peakstride", "Monsoon Trail", "Ivory Kite",
    "Brick Lane", "Vastra", "Quillon", "Ember Row", "Sutra", "Lattice", "Nomad Knit", "Cedar & Salt",
    "Bombay Weave", "Juniper", "Haze Studio", "Marigold", "Slate Athletic", "Fable", "Zari House", "Coastline",
    "Blue Lotus", "Ashwood", "Pixel Kids", "Stride Lab", "Velvet Moth", "Crestline", "Tamarind", "Orbit Active",
    "Banyan", "Paisley Post",
]
COLOURS = ["Black", "White", "Navy Blue", "Blue", "Grey", "Olive", "Maroon", "Beige", "Red", "Green", "Pink",
           "Yellow", "Mustard", "Teal", "Lavender", "Brown", "Charcoal", "Off White", "Peach", "Rust"]
APPAREL = ["XS", "S", "M", "L", "XL", "XXL"]
WAIST = ["28", "30", "32", "34", "36", "38"]
SHOES = ["UK6", "UK7", "UK8", "UK9", "UK10", "UK11"]
KIDS = ["2-3Y", "4-5Y", "6-7Y", "8-9Y", "10-11Y"]
FREE = ["Onesize"]

# category -> (genders, sizes, mrp range in rupees, nouns, fabrics)
CATEGORIES = {
    "T-Shirts": (["Men", "Women", "Boys", "Girls"], APPAREL, (499, 1999), ["T-shirt", "Polo T-shirt", "Graphic Tee",
                 "Crew Neck Tee", "Henley T-shirt"], ["Cotton", "Pure Cotton", "Cotton Blend", "Polyester"]),
    "Shirts": (["Men", "Women"], APPAREL, (899, 3499), ["Casual Shirt", "Formal Shirt", "Oxford Shirt",
               "Linen Shirt", "Denim Shirt"], ["Cotton", "Linen", "Linen Blend", "Denim"]),
    "Jeans": (["Men", "Women"], WAIST, (1199, 4999), ["Slim Fit Jeans", "Skinny Jeans", "Straight Jeans",
              "Relaxed Fit Jeans", "Bootcut Jeans", "Mom Jeans"], ["Denim", "Stretchable Denim"]),
    "Trousers": (["Men", "Women"], WAIST, (999, 3999), ["Chinos", "Formal Trousers", "Cargo Trousers",
                 "Joggers"], ["Cotton", "Polyester", "Viscose Rayon"]),
    "Kurtas": (["Men", "Women"], APPAREL, (699, 4999), ["Kurta", "Straight Kurta", "Anarkali Kurta",
               "A-Line Kurta", "Kurta Set"], ["Cotton", "Rayon", "Silk Blend", "Chanderi"]),
    "Dresses": (["Women", "Girls"], APPAREL, (999, 5999), ["Maxi Dress", "Wrap Dress", "Fit and Flare Dress",
                "Bodycon Dress", "Shirt Dress"], ["Viscose Rayon", "Georgette", "Cotton", "Crepe"]),
    "Sarees": (["Women"], FREE, (999, 14999), ["Saree", "Banarasi Saree", "Kanjeevaram Saree", "Chiffon Saree"],
               ["Silk", "Silk Blend", "Chiffon", "Cotton"]),
    "Sweatshirts": (["Men", "Women", "Boys"], APPAREL, (999, 3499), ["Sweatshirt", "Hooded Sweatshirt",
                    "Zip-Up Hoodie"], ["Fleece", "Cotton Blend"]),
    "Jackets": (["Men", "Women"], APPAREL, (1999, 8999), ["Bomber Jacket", "Denim Jacket", "Puffer Jacket",
                "Biker Jacket"], ["Polyester", "Denim", "Nylon"]),
    "Sneakers": (["Men", "Women"], SHOES, (1499, 9999), ["Sneakers", "Running Shoes", "Training Shoes",
                 "Walking Shoes"], ["Mesh", "Synthetic", "Canvas", "Leather"]),
    "Casual Shoes": (["Men", "Women"], SHOES, (1299, 6999), ["Loafers", "Boat Shoes", "Derbys", "Slip-Ons"],
                     ["Leather", "Suede", "Canvas"]),
    "Kids Wear": (["Boys", "Girls"], KIDS, (399, 1999), ["Clothing Set", "Romper", "Shorts", "Pyjama Set"],
                  ["Cotton", "Organic Cotton"]),
    "Handbags": (["Women"], FREE, (999, 7999), ["Tote Bag", "Sling Bag", "Shoulder Bag", "Clutch"],
                 ["PU", "Leather", "Canvas"]),
    "Watches": (["Men", "Women"], FREE, (1499, 14999), ["Analogue Watch", "Chronograph Watch", "Smart Watch"],
                ["Stainless Steel", "Leather Strap", "Silicone Strap"]),
}
FITS = ["Slim Fit", "Regular Fit", "Relaxed Fit", "Oversized", "Tailored Fit"]
PATTERNS = ["Solid", "Striped", "Printed", "Checked", "Self Design", "Embroidered", "Colourblocked"]
OCCASIONS = ["Casual", "Formal", "Party", "Festive", "Sports", "Lounge"]
ADJ = ["Classic", "Essential", "Everyday", "Premium", "Vintage", "Minimal", "Urban", "Heritage", "Breezy", "Bold"]
NOW = datetime(2025, 6, 1, tzinfo=timezone.utc)


def style(rng):
    category = rng.choice(list(CATEGORIES))
    genders, sizes, (lo, hi), nouns, fabrics = CATEGORIES[category]
    gender = rng.choice(genders)
    brand = rng.choice(BRANDS)
    fabric, pattern, fit = rng.choice(fabrics), rng.choice(PATTERNS), rng.choice(FITS)
    noun = rng.choice(nouns)
    name = f"{brand} {gender} {rng.choice(ADJ)} {pattern} {fabric} {noun}"
    mrp = int(round(rng.uniform(lo, hi) / 100)) * 100 - 1
    discount = rng.choices([0, 10, 20, 30, 40, 50, 60, 70], weights=[10, 12, 15, 18, 18, 14, 8, 5])[0]
    discount = max(0, discount + rng.randint(-4, 4))
    price = max(99, mrp * (100 - discount) // 100)
    colours = rng.sample(COLOURS, k=rng.choice([1, 1, 2, 2, 3]))
    size_count = len(sizes) if len(sizes) == 1 else rng.randint(3, len(sizes))
    picked = sizes[:size_count] if rng.random() < 0.5 else sorted(rng.sample(sizes, size_count), key=sizes.index)
    skus = []
    for c in colours:
        for s in picked:
            stock = 0 if rng.random() < 0.15 else rng.randint(1, 60)
            skus.append({"size": s, "colour": c, "stock": stock})
    created = NOW - timedelta(days=rng.randint(0, 540), seconds=rng.randint(0, 86399))
    return {
        "name": name,
        "brand": brand,
        "category": category,
        "gender": gender,
        "description": f"{fit} {pattern.lower()} {noun.lower()} in {fabric.lower()} by {brand}. "
                       f"Ideal for {rng.choice(OCCASIONS).lower()} wear.",
        "mrpPaise": mrp * 100,
        "pricePaise": price * 100,
        "attributes": {"fabric": fabric, "pattern": pattern, "fit": fit, "occasion": rng.choice(OCCASIONS)},
        "popularity": int(rng.paretovariate(1.2) * 10) % 100000,
        "createdAt": created.isoformat().replace("+00:00", "Z"),
        "skus": skus,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--styles", type=int, default=100_000)
    ap.add_argument("--batch", type=int, default=1000)
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--seed", type=int, default=42)
    args = ap.parse_args()

    rng = random.Random(args.seed)
    batches = []
    for start in range(0, args.styles, args.batch):
        batches.append([style(rng) for _ in range(min(args.batch, args.styles - start))])
    skus = sum(len(s["skus"]) for b in batches for s in b)

    t0 = time.monotonic()
    with ThreadPoolExecutor(args.threads) as pool:
        created = sum(r["created"] for r in pool.map(lambda b: post_json("/v1/admin/styles/batch", b), batches))
    elapsed = time.monotonic() - t0
    write_result("seed", {
        "styles": created,
        "skus": skus,
        "seconds": round(elapsed, 1),
        "styles_per_second": round(created / elapsed),
    })


if __name__ == "__main__":
    main()
