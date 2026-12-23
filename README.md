<div align="center">

**English** | [Русский](README.ru.md)

<img src="src/main/resources/assets/flmc/icon.png" alt="FLMC Icon" width="112" height="112" />

# FLMC: Tectonic Overworld

**Independent clean-room tectonic, hydrological, and climatic Overworld terrain generation for Minecraft 26.4.1 (Fabric).**

[![Minecraft](https://img.shields.io/badge/Minecraft-26.4.1-2ea44f?logo=minecraft&logoColor=white)](https://www.minecraft.net/)
[![Fabric Loader](https://img.shields.io/badge/Fabric_Loader-0.20.1%2B-dbd0b4?logo=fabric&logoColor=black)](https://fabricmc.net/)
[![Java](https://img.shields.io/badge/Java-25%2B-ed8b00?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Version](https://img.shields.io/badge/Version-1.1.0%2B26.4.1-4b8bbe)](CHANGELOG.md)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

</div>

---

**FLMC: Tectonic Overworld** overhauls Overworld terrain generation in **Minecraft 26.4 / 26.4.1** (data pack format `129`) using compiled Java tectonic fields, multi-scale geomorphology, and native 26.4.1 material rules — delivering expansive continents, deep ocean basins, natural mountain fold belts, stratovolcanoes with underground sulfur caves and surface geothermal geysers, rain-shadow climates, karst landscapes, continuous rivers, and structure-safe plains.

## Features

- **Continents, Deep Oceans & Submarine Shelves** — Large continents and island arcs separated by deep abyssal basins (`Y ≈ -10..24`) and continental slopes. Every oceanic island rises smoothly from a broad submarine shield pedestal (`C2` quintic interpolation), eliminating isolated vertical pillars in open water.
- **Gradual Beaches & Isotropic Steep Cliffs** — Wide, gently sloping sandy beaches alternate with rocky coastal headlands near mountainous shores. A custom 2D Euclidean slope condition (`flmc:slope`, `sqrt(gx² + gz²)`) removes directional staircase grass artifacts on diagonal cliffs.
- **Balanced Mountain Fold Belts & Broad Foothills** — Mountain ranges follow elongated tectonic convergence belts surrounded by broad rolling piedmont foothills. Convex summit-shoulder rounding (`GeoMath.roundedRidge`) produces natural alpine crests around `Y ≈ 160–210` (with rare regional massifs capped smoothly below `Y ≈ 236`), avoiding razor-thin needles and concentric "onion-ring" biome bullseyes.
- **Structure-Safe Terrain & Beardifier Alignment** — A lightweight surface-structure guard (`StructureTerrainGuardMixin`) restricts villages, pillager outposts, mansions, pyramids, temples, and camps to gentle, low-altitude terrain (`Y <= 118`), while `preliminary_surface_level`, `chunk_surface_level`, and `terrain_3d` vertical density gradients are calibrated to `minecraft:beardifier` so buildings neither float in mid-air nor get buried in cliff walls.
- **Stratovolcanoes, Sulfur Caves & Geothermal Hot Springs** — Rare conical stratovolcanoes (both continental volcanic arcs and oceanic volcanic islands) feature summit calderas, basalt/tuff/blackstone strata, and sulfur/cinnabar fumarole crusts. Beneath volcanoes, 3D climate routing automatically spawns Minecraft 26.2+ **`minecraft:sulfur_caves`**, while lower flanks generate steaming geothermal pools with active `potent_sulfur` + `magma_block` geysers.
- **Orographic Rain Shadow** — Upwind mountain barrier integration boosts moisture on windward flanks and dries out leeward rain-shadow basins into steppes, savannas, badlands, and deserts.
- **Karst Provinces** — Arid inland plateau mesas and terracotta caprock buttes in warm dry interiors, paired with rounded limestone/calcite karst hills along shallow humid coastal embayments.
- **Continuous Rivers, Glacial U-Valleys, Lakes & Lowland Swamps** — Rare, wide rivers carve parabolic glacial troughs right through mountain ranges without cutting off mid-continent and taper cleanly at beaches so river biomes do not wedge between beaches and oceans. Broad inland lakes generate with gently sloped islands, and swamps occupy dedicated flat lowland basins away from windswept hills.
- **Rare Surface Cave Entrances & High Performance** — Surface swiss-cheese holes are sealed except at rare major cave mouths leading into enlarged deep cavern networks. Uses zero-reference `ThreadLocal` primitive column caching for lock-free multi-threaded chunk generation.

## Requirements & Installation

### Requirements
- **Minecraft:** `26.4` or `26.4.1`
- **Java:** `25` or newer
- **Fabric Loader:** `0.20.1` or newer
- **Fabric API:** `0.170.1+26.4.1` (or newer for `26.4.x`)

### Installation
1. Download **`flmc-1.0.3+26.4.1.jar`** from the [Releases](https://github.com/pochemu-august/flmc/releases) page (do not install the `-sources.jar` developer archive).
2. Place `flmc-1.1.0+26.4.1.jar` and `fabric-api` into your `.minecraft/mods` directory.
3. Launch Minecraft `26.4.1` (Fabric) and **create a new world** (*Default* world preset) — tectonic Overworld generation activates automatically.

## Configuration (`config/flmc.json`)

On first launch, FLMC generates `config/flmc.json` with sanitized bounds:

| Option | Default | Range | Description |
| :--- | :---: | :---: | :--- |
| `continentScale` | `1.0` | `0.4 – 4.0` | Horizontal scale multiplier for continents and ocean basins |
| `climateScale` | `1.0` | `0.4 – 4.0` | Horizontal scale multiplier for planetary meridian and moisture zones |
| `enablePlanetaryLatitude` | `true` | `true / false` | Simulates spherical North-South solar latitude, Hadley cells, and Coriolis winds |
| `planetPoleToEquatorBlocks` | `11000.0` | `4000 – 40000` | Distance in blocks from Pole to Equator along the Z meridian (`Z=0` is Temperate) |
| `mountainHeightScale` | `1.0` | `0.35 – 1.6` | Vertical relief multiplier for foothills and alpine ranges |
| `maxMountainElevation` | `232.0` | `140.0 – 280.0` | Smooth asymptotic summit elevation ceiling (in block Y) |
| `enableVolcanoes` | `true` | `true / false` | Enables stratovolcanoes, calderas, and sub-volcanic sulfur caves |
| `volcanoFrequency` | `1.0` | `0.1 – 2.5` | Relative spawn density of stratovolcano cells |
| `enableSulfurHotSprings` | `true` | `true / false` | Enables surface geothermal sulfur pools and geysers on volcano flanks |
| `enableKarst` | `true` | `true / false` | Enables inland mesas/buttes and shallow-bay coastal karst hills |
| `karstIntensity` | `1.0` | `0.1 – 1.6` | Vertical relief multiplier for karst formations |
| `disableVanillaBadlandsPillars` | `true` | `true / false` | Suppresses thin 2–4 block vanilla `eroded_badlands` needle pillars |
| `enableRainShadow` | `true` | `true / false` | Enables directional windward/leeward orographic moisture gradients |
| `rainShadowStrength` | `1.0` | `0.0 – 2.0` | Intensity multiplier for the orographic rain-shadow effect |
| `riverScale` | `1.0` | `0.5 – 3.0` | Horizontal spacing multiplier for major river drainage networks |
| `lakeFrequency` | `1.0` | `0.0 – 2.0` | Spawn frequency of large inland lake basins with islands |
| `restrictStructuresToFlatTerrain` | `true` | `true / false` | Filters villages/outposts/temples off steep cliffs and high peaks |
| `maxStructureElevation` | `116` | `80 – 220` | Maximum terrain Y allowed for surface land structures |
| `maxStructureAdjacentStepDelta` | `3` | `2 – 8` | Maximum Y delta per 7-block grid step under a structure |
| `maxStructureOuterSlopeDelta` | `9` | `4 – 20` | Maximum Y delta across the full `56×56` structure grid |

## Compatibility

- **Biome Mods:** Fully compatible with Overworld biome injectors (*Biomes O' Plenty*, *Nature's Spirit*, *TerraBlender*, Fabric Biome API `v1`) — FLMC drives the `minecraft:overworld` `NoiseRouter` and `MaterialRule` without replacing the multi-noise biome source.
- **Performance & LOD Mods:** Thread-safe and tested for parallel chunk generation alongside **C2ME**, **Noisium**, **Lithium**, **Sodium**, **Distant Horizons**, and **Voxy**.
- **Other Overworld Datapacks:** As with any mod overriding `data/minecraft/worldgen/noise_settings/overworld.json`, datapacks that replace `overworld.json` directly cannot be active simultaneously unless merged.

## Building & Testing

```bash
# Windows (PowerShell / CMD)
.\gradlew.bat clean build

# Linux / macOS
./gradlew clean build
```

- Output mod JAR: `build/libs/flmc-1.0.3+26.4.1.jar`
- The JUnit 5 integration suite (`FlmcWorldgenTest`) boots Minecraft `26.4.1`'s `RegistryDataLoader`, validates every format `129` JSON schema, verifies mountain elevation bounds, checks `140,000+` ocean probes for absence of vertical pillars, tests extreme coordinates up to `±29,999,984`, and verifies 8-thread deterministic concurrency.

## Changelog

See **[CHANGELOG.md](CHANGELOG.md)** for full release history (`1.0.3+26.4.1`, `1.0.2+26.4.1`, `1.0.1+26.4.1`, and `1.0.0+26.4.1`).

## Clean-Room Disclaimer

**FLMC: Tectonic Overworld** is a 100% independent **clean-room** implementation written from scratch using standard mathematical and geomorphological algorithms (Musgrave ridged multifractals, Perlin quintic `C2` interpolation, Voronoi hotspot grids, finite-difference orographic gradients) and official Minecraft 26.4.1 / Fabric APIs.

This project contains **zero** source code, JSON configurations, data packs, textures, namespaces, or other copyrighted material from any third-party proprietary world-generation mod, and is **not affiliated with, endorsed by, or connected to** the authors of any other terrain-generation mods. All code and data resources operate exclusively under the `flmc` namespace.

## License

Released under the **[MIT License](LICENSE)** (`Copyright (c) 2026 pochemu-august`).
