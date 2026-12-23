# Changelog

All notable changes to **FLMC: Tectonic Overworld** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html) (`MAJOR.MINOR.PATCH+MC_VERSION`).

---

## [1.0.3+26.4.1] - 2026-12-23

### Fixed
- **Eliminated Rectangular Shoreline Sand Walls & Dry Water Pits (`NoiseBasedAquifer` Fix):** Separated `flmc:aquifer_surface_level` (`surface - 18`, pinned `<= 51` near `Y <= 72`) from `preliminary_surface_level` so Minecraft 26.4.1's `NoiseBasedAquifer.adjustSurfaceLevel` (`surf + 8 < 63`) always uses global sea-level water (`Y = 63`) across beaches, coasts, rivers, lakes, and swamps instead of generating rectangular sand barrier dams and dry air pockets below sea level.
- **Strict Shoreline Land/Water Threshold & Coastal Dune Relief:** Anchored continental dry land strictly at `Y >= 64.6` (`cont > 0`) and open water basins strictly below `Y = 62` (`cont < 0`), while enabling positive-biased coastal dune/hillock undulation right down to the upper beach (`Y >= 64.6`) to eliminate parallel 1-block contour staircases along desert and plains coastlines.
- **Real-World Macro Climate Belts & Structured Biome Transitions:** Expanded synoptic temperature and humidity wavelengths to `~6,000–8,000` blocks with balanced geographic proportions (`~35%` Temperate heartland, `~20%` Warm, `~18%` Boreal, `~14%` Hot, `~13%` Polar), prevented warm/temperate hills below `Y = 166` from turning into white snow next to savannas, and ensured rivers inside winter zones remain `frozen_river` without warm green forest strips.
- **Reduced Underground Tunnel Clutter (~75% Fewer Random Tunnels):** Disabled legacy worm/ravine carvers (`cave`, `cave_extra_underground`, `canyon` -> `probability: 0.0`), removed `noodle` and `spaghetti_2d` tunnel mazes from `final_density.json`, and tightened `cave_cheese` / `entrances` thresholds so underground stone remains ~93% solid rock punctuated by rare, meaningful deep cavern systems.

> **Кратко на русском (`1.0.3+26.4.1`):** полностью убраны квадратные песчаные дамбы и сухие ямы ниже уровня моря у берегов и рек (исправлен `aquifer_surface_level` для `NoiseBasedAquifer`); введён жёсткий порог уровня суши (`Y >= 64.6`) и воды (`Y < 62`) с естественными прибрежными дюнами без параллельных 1-блочных ступенек; переработана климатическая система в крупные реалистичные пояса (`~6000–8000` блоков) с правильными пропорциями биомов (без снега рядом с саванной и без зелёных полос вдоль рек посреди зимы); количество подземных тоннелей уменьшено примерно на 75%.

---

## [1.0.2+26.4.1] - 2026-12-23

### Fixed
- Eliminated mid-slope vertical discontinuities, restored multi-octave mountain/inland erosion detail, upgraded `StructureTerrainGuardMixin` to a dense `9×9` grid, and suppressed thin vanilla `eroded_badlands` needle pillars.

---

## [1.0.1+26.4.1] - 2026-12-23

### Fixed
- Added wide submarine pedestals for oceanic islands/volcanoes, capped excessive `Y = 292` peaks, hardened thread safety, and added bilingual documentation (`EN` / `RU`).

---

## [1.0.0+26.4.1] - 2026-12-23

### Added
- Initial clean-room tectonic Overworld generator for **Minecraft `26.4.1`** (Fabric, data pack format `129`).

[1.0.3+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.2...v1.0.3
[1.0.2+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.1...v1.0.2
[1.0.1+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
[1.0.0+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
