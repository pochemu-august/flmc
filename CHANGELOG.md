# Changelog

All notable changes to **FLMC: Tectonic Overworld** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html) (`MAJOR.MINOR.PATCH+MC_VERSION`).

---

## [1.0.1+26.4.1] - 2026-12-23

### Fixed
- **Ocean Pillars Eliminated:** Standardized all 2D/3D noise frequencies on Minecraft's native `0.25` quart coordinate scale, bounded domain-warp Jacobians to prevent spatial folding, replaced narrow archipelago ridges with broad 2-octave submarine plateaus, added wide submarine shield pedestals to oceanic volcanoes, and restricted coastal karst hills strictly to shallow coastal embayments (`macroPlateCont >= -0.14`).
- **Balanced Mountain Heights & Rounded Summits:** Tuned main alpine ranges into `Y ≈ 160–210` with rare regional massifs capped smoothly below `Y = 236`, widened rolling piedmont foothills, and added `C1` convex summit-shoulder rounding (`GeoMath.roundedRidge`) to eliminate sharp upper needles and vertical top walls.
- **Structure Terrain Guard & Beardifier Alignment:** Added `StructureTerrainGuardMixin` to restrict surface land structures (villages, pillager outposts, mansions, pyramids, temples, camps) to gentle, low-altitude terrain (`Y <= 118`), and aligned `preliminary_surface_level` (`surface - 4`) and `terrain_3d` (`1/32` vertical slope) with `minecraft:beardifier` so buildings neither float in mid-air nor cut halfway into mountain cliffs.
- **Thread Safety & Extreme Coordinates:** Published `FlmcConfig` via a `volatile` snapshot with `NaN`/`Infinity` sanitization, extracted shared double-precision stratovolcano cell math into `VolcanoGrid` (safe beyond `|X|, |Z| > 10,000,000`), and hardened weak-keyed model caching without retaining world or server references.

### Added
- Bilingual documentation ([README.md](README.md) in English and [README.ru.md](README.ru.md) in Russian) and expanded 5-part JUnit 5 verification suite (`FlmcWorldgenTest`).

### Removed
- Removed legacy external compatibility alias directory so 100% of resources reside exclusively under the `flmc` namespace.

> **Кратко на русском (`1.0.1+26.4.1`):** устранены одиночные вертикальные столбы в океане (все острова и морские вулканы получили широкие подводные основания), снижена и сглажена высота горных хребтов (`Y ≈ 160–210`, редкие пики до `236`), добавлен фильтр рельефа для деревень и наземных структур (`Y <= 118`, пологий уклон без зависаний в воздухе и врезаний в скалы), усилена потокобезопасность под C2ME и добавлена двуязычная документация (`EN` / `RU`).

---

## [1.0.0+26.4.1] - 2026-12-23

### Added
- Initial clean-room tectonic Overworld generator for **Minecraft `26.4.1`** (Fabric, data pack format `129`).
- Custom `flmc:tectonic_field` vector-compiled density function, `flmc:slope` 2D Euclidean slope material condition, `flmc:density_threshold` material condition, and `flmc:sulfur_hot_spring` geothermal geyser feature.
- Native `NoiseRouter` 3D climate integration spawning Minecraft 26.2+ `minecraft:sulfur_caves` underneath stratovolcanoes.

> **Кратко на русском (`1.0.0+26.4.1`):** первый релиз независимого тектонического генератора Верхнего мира для Minecraft `26.4.1` (Fabric, формат `129`) со стратовулканами, серными пещерами, геотермальными источниками, дождевой тенью, карстом, речными долинами и озёрами.

[1.0.1+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.1...HEAD
[1.0.0+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
