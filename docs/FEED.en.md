# Serving recipes from a Custom Feed

*Français : [FEED.md](FEED.md)*

Toque can sync read-only recipes from any HTTP or HTTPS server that exposes Toque's own
`toque-recettes-1` JSON format (*Settings › Recipes › Custom Feed*). Unlike Mealie or Tandoor,
each step can already carry structured `weigh` and `machine` settings (see
[RECIPES.en.md](RECIPES.en.md)), so Toque does not have to guess them from free text.

The robot syncs on demand or every night (when automatic sync is enabled) and only downloads
recipes whose revision or photo changed.

## Address and authentication

Enter the server's base URL on the robot (for example `http://recipes.lan:8080` or
`https://recipes.example.com/feed`). If you include `/recipes` at the end, Toque strips it
automatically. Custom CA certificates installed on the robot are accepted.

An optional **Bearer token** can be configured:
- Toque sends `Authorization: Bearer <token>` on every API request.
- For photos, the token is sent **only** if the image URL has the exact same origin (scheme, host
  and port) as the feed base URL.
- Toque also sends `Accept: application/json` and `Accept-Language: <code>`.

## Endpoints

Toque requests `GET <base>/recipes?page=1&perPage=500` (then `page=2`, … up to 1,500 pages). Two
response shapes are supported.

### 1. Paginated index + per-recipe endpoint (recommended for larger feeds)

`GET /recipes?page=1&perPage=100`

```json
{
  "format": "toque-feed-1",
  "name": "Home Kitchen",
  "total": 2,
  "hasNext": false,
  "items": [
    {
      "id": "carrot-soup",
      "revision": "2026-04-12T10:00:00Z",
      "provider": "My Blog",
      "image": "/images/carrot-soup.jpg",
      "imageHash": "a1b2c3d4"
    },
    {
      "id": "rice-pudding",
      "revision": "v3",
      "image": "https://recipes.example.com/images/rice-pudding.jpg",
      "recipe": {
        "title": "Rice pudding",
        "servings": 4,
        "steps": [
          { "text": "Pour in the milk.", "weigh": { "label": "milk", "grams": 1000 } },
          { "text": "Cook slowly.", "machine": { "program": "manuel", "seconds": 1800, "tempC": 90, "speed": 1, "reverse": true } }
        ]
      }
    }
  ]
}
```

When an item does **not** include an inline `recipe` object, Toque fetches changed recipes in
batches when supported (`POST /recipes/batch` with `{"ids": ["carrot-soup", ...]}` returning
`{"recipes": [ ... ]}`), falling back automatically to individual requests on HTTP 404/405:

`GET /recipes/<id>`

```json
{
  "id": "carrot-soup",
  "title": "Carrot soup",
  "category": "Soups",
  "tags": ["vegetarian"],
  "servings": 4,
  "prepMinutes": 10,
  "totalMinutes": 35,
  "difficulty": 1,
  "ingredients": [
    { "group": "", "items": [
      { "qty": "500", "unit": "g", "name": "carrots" },
      { "qty": "600", "unit": "g", "name": "water" }
    ]}
  ],
  "steps": [
    { "text": "Add the carrots and chop.", "machine": { "program": "manuel", "seconds": 8, "speed": 5 } },
    { "text": "Pour in the water.", "weigh": { "label": "water", "grams": 600 } },
    { "text": "Cook.", "machine": { "program": "manuel", "seconds": 1200, "tempC": 100, "speed": 1 } }
  ]
}
```

### 2. Single-file `toque-recettes-1` document

For a small static feed, `GET /recipes?page=1&perPage=100` can directly return a standard
`toque-recettes-1` file (the same shape as an exported Toque recipe file, with an `id` on each
recipe):

```json
{
  "format": "toque-recettes-1",
  "recipes": [
    {
      "id": "carrot-soup",
      "revision": "1",
      "image": "/images/carrot-soup.jpg",
      "title": "Carrot soup",
      "steps": [
        { "text": "Pour in the water.", "weigh": { "label": "water", "grams": 600 } },
        { "text": "Cook.", "machine": { "program": "manuel", "seconds": 1200, "tempC": 100, "speed": 1 } }
      ]
    }
  ]
}
```

## Field rules and sync behaviour

- **`id`** (required): 1 to 80 characters matching `[A-Za-z0-9._-]` (no `..` or slashes). Stored on
  the robot as `feed-<id>`.
- **`revision`** (or `updatedAt`, optional): any string that changes when the recipe changes. If
  omitted on an inline recipe, Toque hashes the JSON payload.
- **`provider`** & feed-level **`name`** (optional): short source/provider label (up to 32
  characters) shown as the recipe card badge, in the recipe byline, and as an individual source
  filter on both the robot and the companion. An item or recipe `provider` overrides a feed-level
  `name`; if both are omitted, Toque displays the generic *Custom Feed* label.
- **`image`** & **`imageHash`** (optional): absolute `http(s)://` URL or root-relative `/path`
  resolved against the feed's origin. Downloaded and resized to WebP (max 800 px). Changing
  `imageHash` (or `image`) triggers a re-download.
- **Pagination & deletions**: `hasNext` (boolean, or `nextPage != null`) controls paging. Recipes
  missing from the server are removed on the robot only after a complete listing (`!hasNext` and
  all `total` items seen). Network or auth errors keep existing local recipes intact.
- **Compatibility & safety**: recipes using programs or temperatures unsupported by the active
  robot are skipped. Every imported machine setting is marked `needsReview = true` (confirmed
  before starting unless disabled in *Settings › Cooking*) and validated by Toque's safety rules.
  For the full recipe and step schema, see [RECIPES.en.md](RECIPES.en.md).
