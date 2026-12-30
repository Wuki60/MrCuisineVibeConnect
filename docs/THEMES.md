# Themes

`Ui` owns the active `ThemePalette` (defined in `ui/ThemePalette.kt`) and exposes the centralized colour tokens used across screens and widgets. There is no separate preference store, hardware writer, or companion protocol extension for named themes.

## Built-in palettes

Five palettes are registered in `ThemePalettes`:

| ID | Display key | Mode | Characteristics |
|---|---|---|---|
| `original` | `Toque original` | Dark | Deep navy background gradient, flat surfaces, zero card elevation |
| `light` | `Clair` | Light | Cool off-white background gradient, flat white surfaces, zero card elevation |
| `flat-dark` | `Sombre uni` | Dark | Uniform dark grey background with no gradient variation or card elevation |
| `christmas` | `Noël` | Dark | Evergreen vertical gradient, cranberry-red surface gradients, gold bevels, `raisedControls`, warm yellow ring defaults |
| `soft-classic` | `Classique doux` | Light | Soft grey-white surfaces, charcoal text, amber default accent, `raisedControls`, white ring defaults |

Display names are translated at read time via French `trKey` keys and `tr`. Persisted IDs are stable and independent of the interface language.

## Preferences, accents, and migration

- `Prefs` stores `themeId`; unknown IDs fall back to `original`. On first read, the legacy `lightTheme` boolean migrates to `light` or `original` without altering accent, ring, or unrelated preferences.
- `Ui.applyPreferences(prefs)` restores the palette and screen accent together at startup, from **Settings › Screen**, and on companion updates.
- `Prefs.selectTheme(id)` clears the screen accent override (`0`, meaning palette default) only when the resolved theme changes; reselecting the current theme keeps any custom accent. `resetThemeColours` clears only the screen accent override, leaving knob lighting settings unchanged.
- `Ui.setTheme(Boolean)` remains as a compatibility entry point and preserves custom accents. `Ui.setTheme(String)` applies the resolved palette and its default accent in memory.
- `Ui.setAccent` validates colour-wheel values (falling back to the active theme default) and computes readable `ACCENT_INK` on dark palettes when an accent is too faint against surfaces, gradients, or translucent accent chips.
- Companion compatibility: the wire protocol reports only `dark` or `light` plus the resolved accent, keeping named-theme selection local to the robot. See [COMPANION.md](COMPANION.md#named-robot-themes-and-older-phones).

## Surface and relief rules

- `original`, `light`, and `flat-dark` keep flat surfaces (`raisedControls = false`, zero card elevation).
- `christmas` and `soft-classic` enable `raisedControls = true` (`cardElevation = 4f`, secondary buttons `2f`).
- `Ui.reliefSurface(radius, inset, selected)` constructs native gradient and layered highlight/shadow drawables when views are built or refreshed, avoiding bitmap blur and per-frame allocation. Visual relief does not alter padding, hit targets, control order, or navigation.
- On `raisedControls` themes, home tiles omit the circular accent disc behind icons (`soft-classic` uses grey outline ink `TEXT2`; `christmas` uses resolved `ACCENT_INK`), the home search field uses an inset recessed surface (`inset = true`), and selected manual cards retain an accent outline.

## Decorative ring defaults

- Palettes supply `ringTint` and `ringStandbyTint` defaults (`WHITE` for `original`, `light`, `flat-dark`, and `soft-classic`; `YELLOW` for `christmas`) with no automatic brightness changes.
- `Prefs` resolves theme ring defaults only when the user has not explicitly saved a tint override; explicit awake/standby tints and custom mixes survive theme changes.
- Status colours (**Colours on the knob**) remain authoritative whenever status mode is enabled. Ring reset clears only the two decorative tint overrides without modifying brightness, status mode, or screen colours.

## Fixed-colour exceptions

Warning chips and the fault panel read centralized `Ui` tokens. The following fixed colours are intentionally retained outside palette tokens:

- photo scrims and photo initials,
- QR code contrast and low-brightness standby,
- physical LED swatches and accent-wheel selection marks,
- icon cutout paints, pressed Turbo icon, and return-bubble border,
- the scale's translucent warning wash.

Muted text contrast on legacy palettes (`original` and `light`) is likewise preserved as-is.
