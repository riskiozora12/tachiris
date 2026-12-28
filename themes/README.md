# TachiRust downloadable themes

300 themes, one small JSON each (`theme-001.json` … `theme-300.json`), indexed
by `catalog.json`. The app fetches the catalog and individual themes from the
raw GitHub URLs of this folder:

- `https://raw.githubusercontent.com/riskiozora12/tachiris/main/themes/catalog.json`
- `https://raw.githubusercontent.com/riskiozora12/tachiris/main/themes/theme-001.json`

Wallpapers are procedural (gradient + pattern + seed in the JSON) and rendered
in-app, so no preview images are hosted here. A copy of `catalog.json` is also
bundled in the APK (`app/src/main/assets/themes/catalog.json`) as the offline /
pre-push fallback; keep the two in sync when the catalog changes. Downloaded
themes are cached in the app and then work fully offline. Turning a theme off
returns to the exact default UI; the app logo never changes.
