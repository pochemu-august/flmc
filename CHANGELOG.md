# Changelog

All notable changes to **FLMC: Tectonic Overworld** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html) (`MAJOR.MINOR.PATCH+MC_VERSION`).

---

## [1.0.2+26.4.1] - 2026-12-23

### Fixed
- **Eliminated Mid-Slope Vertical Cuts & Underground Density Shelves:** Replaced all piecewise `if (cont < ...)` branches in `TectonicWorldModel` (which caused coastal headlands to drop abruptly at `cont = 0.08`) with a single unified `C2`-continuous elevation curve, removed discontinuous `range_choice` step cuts in `final_density.json`, and coupled `ridges` watershed sign smoothly to `riverNetworkNoise` (`GeoMath.smoothSign`) so biome routers never jump across dry hillsides.
- **Restored Natural Scale & Multi-Octave Erosion Detail (No "Saucers" or Contour Steps):** Removed the global `0.25` quart over-stretching and added multi-octave rolling hills, mesoscale erosion gullies, micro-surface relief, and rocky craggy mountain ridgelines (`GeoMath.craggyRidge`, peaks `Y ≈ 160–220`, capped below `Y = 232`) while keeping oceanic submarine island pedestals wide and smooth.
- **Eliminated Trenches Under Villages & Thin Badlands Horizon Pillars:** Restricted legacy `minecraft:canyon` and `minecraft:cave` carvers to deep underground (`Y <= 28..34`), completely sealed top-34-block noise caves underneath low-relief plains (`reliefFactor < 0.26`), upgraded `StructureTerrainGuardMixin` to a dense `9×9` (7-block step) grid checking adjacent local slope steps, and added `SurfaceExtensionsMixin` (`disableVanillaBadlandsPillars = true`) to suppress vanilla's thin 2–4 block `eroded_badlands` terracotta needle pillars.
- **Biome & Topography Phase Alignment:** Synchronized all climate routers (`temperature`, `vegetation`, `continents`, `erosion`, `ridges`) to the exact same block-coordinate tectonic warp field, coupling elevation lapse rate, river-valley moisture, and plateau dryness.

> **Кратко на русском (`1.0.2+26.4.1`):** полностью убраны вертикальные обрывы/разрезы посреди склонов и подземные ступеньки плотности; возвращён живой естественный масштаб с многооктавной эрозией, осыпями и скалистыми горными гребнями (`Y ≈ 160–220`) без эффекта гигантских «блюдец» и контурных лесенок; закрыты поверхностные овраги/пещеры под деревнями (плотная сетка `9×9` с шагом `7` блоков + ограничение карверов `canyon`/`cave` глубиной `Y <= 28..34`); отключены тонкие ванильные столбы `eroded_badlands` на горизонте и синхронизированы границы биомов с рельефом.

---

## [1.0.1+26.4.1] - 2026-12-23

### Fixed
- Added wide submarine pedestals for oceanic islands/volcanoes, capped excessive `Y = 292` peaks, added initial `StructureTerrainGuardMixin`, hardened `FlmcConfig` thread safety, and published bilingual documentation (`EN` / `RU`).

---

## [1.0.0+26.4.1] - 2026-12-23

### Added
- Initial clean-room tectonic Overworld generator for **Minecraft `26.4.1`** (Fabric, data pack format `129`) with stratovolcanoes, sub-volcanic `minecraft:sulfur_caves`, geothermal hot springs, rain shadow, karst, river valleys, and lakes.

[1.0.2+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.1...v1.0.2
[1.0.1+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
[1.0.0+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
