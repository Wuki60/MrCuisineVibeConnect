# Servir des recettes par un flux personnalisé

*English: [FEED.en.md](FEED.en.md)*

Toque peut synchroniser, en lecture seule, les recettes de n'importe quel serveur HTTP ou HTTPS
qui publie le format JSON `toque-recettes-1` (*Réglages › Recettes › Flux personnalisé*). Contrairement à
Mealie ou Tandoor, chaque étape peut déjà porter ses réglages structurés `weigh` et `machine`
(voir [RECIPES.md](RECIPES.md)), sans que Toque ait à les deviner dans le texte libre.

Le robot synchronise à la demande ou chaque nuit (si la synchro automatique est activée) et ne
retélécharge que les recettes dont la révision ou la photo a changé.

## Adresse et authentification

Saisissez l'adresse de base du serveur sur le robot (par exemple `http://recettes.lan:8080` ou
`https://recettes.exemple.fr/feed`). Si `/recipes` figure à la fin, Toque le retire
automatiquement. Les certificats d'autorité installés sur le robot sont acceptés.

Un **jeton Bearer** facultatif peut être renseigné :
- Toque envoie `Authorization: Bearer <jeton>` sur chaque requête API.
- Pour les photos, le jeton n'est envoyé **que** si l'URL de l'image partage exactement la même
  origine (protocole, hôte et port) que l'adresse de base du flux.
- Toque envoie également `Accept: application/json` et `Accept-Language: <code>`.

## Points d'accès

Toque appelle `GET <base>/recipes?page=1&perPage=500` (puis `page=2`, … jusqu'à 1 500 pages).
Deux formats de réponse sont acceptés.

### 1. Index paginé + fiche par recette (recommandé pour les grands flux)

`GET /recipes?page=1&perPage=100`

```json
{
  "format": "toque-feed-1",
  "name": "Ma Cuisine",
  "total": 2,
  "hasNext": false,
  "items": [
    {
      "id": "soupe-carottes",
      "revision": "2026-04-12T10:00:00Z",
      "provider": "Mon Blog",
      "image": "/images/soupe-carottes.jpg",
      "imageHash": "a1b2c3d4"
    },
    {
      "id": "riz-au-lait",
      "revision": "v3",
      "image": "https://recettes.exemple.fr/images/riz-au-lait.jpg",
      "recipe": {
        "title": "Riz au lait",
        "servings": 4,
        "steps": [
          { "text": "Verser le lait.", "weigh": { "label": "lait", "grams": 1000 } },
          { "text": "Cuire doucement.", "machine": { "program": "manuel", "seconds": 1800, "tempC": 90, "speed": 1, "reverse": true } }
        ]
      }
    }
  ]
}
```

Lorsqu'une entrée ne contient pas d'objet `recipe` intégré, Toque récupère les recettes modifiées
par lots lorsque le serveur le propose (`POST /recipes/batch` avec `{"ids": ["soupe-carottes", ...]}`
renvoyant `{"recipes": [ ... ]}`), ou retombe automatiquement sur des requêtes individuelles en cas de
404/405 :

`GET /recipes/<id>`

```json
{
  "id": "soupe-carottes",
  "title": "Soupe de carottes",
  "category": "Soupes",
  "tags": ["végétarien"],
  "servings": 4,
  "prepMinutes": 10,
  "totalMinutes": 35,
  "difficulty": 1,
  "ingredients": [
    { "group": "", "items": [
      { "qty": "500", "unit": "g", "name": "carottes" },
      { "qty": "600", "unit": "g", "name": "eau" }
    ]}
  ],
  "steps": [
    { "text": "Ajouter les carottes et hacher.", "machine": { "program": "manuel", "seconds": 8, "speed": 5 } },
    { "text": "Verser l'eau.", "weigh": { "label": "eau", "grams": 600 } },
    { "text": "Cuire.", "machine": { "program": "manuel", "seconds": 1200, "tempC": 100, "speed": 1 } }
  ]
}
```

### 2. Fichier unique `toque-recettes-1`

Pour un petit flux statique, `GET /recipes?page=1&perPage=100` peut renvoyer directement un
fichier `toque-recettes-1` classique (le même format qu'un export de recettes Toque, avec un `id`
sur chaque recette) :

```json
{
  "format": "toque-recettes-1",
  "recipes": [
    {
      "id": "soupe-carottes",
      "revision": "1",
      "image": "/images/soupe-carottes.jpg",
      "title": "Soupe de carottes",
      "steps": [
        { "text": "Verser l'eau.", "weigh": { "label": "eau", "grams": 600 } },
        { "text": "Cuire.", "machine": { "program": "manuel", "seconds": 1200, "tempC": 100, "speed": 1 } }
      ]
    }
  ]
}
```

## Règles des champs et synchronisation

- **`id`** (obligatoire) : 1 à 80 caractères parmi `[A-Za-z0-9._-]` (ni `..` ni `/`). Enregistré
  sur le robot sous `feed-<id>`.
- **`revision`** (ou `updatedAt`, facultatif) : chaîne quelconque qui change quand la recette est
  modifiée. Si absente sur une recette intégrée, Toque calcule une empreinte du JSON.
- **`provider`** et **`name`** au niveau du flux (facultatifs) : libellé court du fournisseur
  (32 caractères max), affiché sur la vignette, dans le bandeau de la fiche et comme filtre de
  source sur le robot comme sur le compagnon. Un `provider` sur l'entrée ou la recette prime sur
  `name` ; si les deux manquent, Toque affiche *Flux personnalisé*.
- **`image`** et **`imageHash`** (facultatifs) : URL absolue `http(s)://` ou chemin relatif à la
  racine `/…` résolu sur l'origine du flux. Téléchargée et redimensionnée en WebP (800 px max).
  Changer `imageHash` (ou `image`) déclenche un nouveau téléchargement.
- **Pagination et suppressions** : `hasNext` (booléen, ou `nextPage != null`) pilote les pages.
  Les recettes retirées du serveur ne sont supprimées sur le robot qu'après une liste complète
  (`!hasNext` et tous les `total` éléments reçus). En cas d'erreur réseau ou d'authentification,
  les recettes déjà présentes sont conservées.
- **Compatibilité et sécurité** : les recettes demandant un programme ou une température absents
  du robot choisi sont ignorées. Chaque réglage machine importé est marqué `needsReview = true`
  (à confirmer avant lancement sauf si l'option est désactivée dans *Réglages › Cuisson*) et passe
  par les mêmes règles de sécurité de Toque. Pour le schéma complet des recettes et des étapes,
  voir [RECIPES.md](RECIPES.md).
