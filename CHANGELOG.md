# Changelog

All notable changes to **FLMC: Tectonic Overworld** are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to Semantic Versioning (`MAJOR.MINOR.PATCH+MC_VERSION`).

## [1.0.1+26.4.1] - 2026-12-23

### Fixed
- **Ocean Pillars Eliminated:** Standardized all 2D/3D noise frequencies on Minecraft's native `0.25` quart coordinate scale, reduced domain-warp Jacobians to strictly non-folding bounds, replaced narrow archipelago ridges with broad submarine volcanic plateaus, added wide submarine shield pedestals to oceanic volcanoes, and restricted coastal karst hills strictly to shallow coastal embayments (`macroCont >= -0.14`).
- **Mountain Amplitude & Summit Profile:** Lowered typical mountain range peaks into `Y = 160–210` with rare regional high massifs capped smoothly below `Y = 236`, widened rolling piedmont foothills, and introduced C1 summit-shoulder rounding (`GeoMath.roundedRidge`) to eliminate sharp upper needles and vertical cliff walls.
- **Surface Structure Placement & Beardifier Alignment:** Added `StructureTerrainGuardMixin` to restrict surface land structures (villages, pillager outposts, mansions, pyramids, temples, camps) to gentle, low-slope, low-altitude terrain (`Y <= 118`), aligned `preliminary_surface_level` (`surface - 4`) with `terrain_3d` (`1/32` vertical gradient) and `minecraft:beardifier` so structures neither hang in mid-air nor cut halfway into mountain cliffs.
- **Thread Safety & Extreme Coordinates:** Made `FlmcConfig` publication `volatile` with non-finite input sanitization, unified stratovolcano grid math into `VolcanoGrid` using double-precision offsets safe beyond `|X|, |Z| > 10,000,000`, and synchronized `WeakHashMap` world model caching without retaining world or server references.

### Removed
- Removed legacy external compatibility alias directory and standardized 100% of data-pack resources under the independent `flmc` namespace.

## [1.0.0+26.4.1] - 2026-12-23

### Added
- Initial clean-room tectonic Overworld generator for Minecraft `26.4.1` (Fabric, data pack format `129`).
- Custom `flmc:tectonic_field` density function, `flmc:slope` 2D Euclidean slope material condition, `flmc:density_threshold` material condition, and `flmc:sulfur_hot_spring` geothermal geyser feature.
