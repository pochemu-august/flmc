# Changelog

All notable changes to **FLMC: Tectonic Overworld** are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html) (`MAJOR.MINOR.PATCH+MC_VERSION`).

---

## [1.1.0+26.4.1] - 2026-12-23

### Added
- **Spherical Planetary Climate, Latitude & Oceanity Simulation (`enablePlanetaryLatitude`, `planetPoleToEquatorBlocks`):**
  - Replaced random temperature blobs with a true **spherical planetary latitude engine** (`North <-> South` along `Z` with organic Rossby jet-stream meanders, `West <-> East` prevailing Coriolis winds + maritime/continental oceanity across `X` and `Z`):
    - **Spawn (`Z ≈ 0`)**: Mild Temperate Mid-Latitudes (`~46° N` — Plains, Meadows, Oak/Birch/Flower Forests, sandy coasts).
    - **North (`-Z`)**: Progressively cools through Regional Autumn `Dappled Forest` -> Boreal Pine/Spruce `Taiga` -> `Snowy Taiga` -> unbroken **Arctic Polar Winter (`Z ≈ -5,650`)**.
    - **South (`+Z`)**: Progressively warms through Mediterranean/Subtropical `Savanna` -> dry **Horse-Latitude `Desert`s & Red-Rock `Badlands` (`Z ≈ +3,600`)** -> humid **Equatorial ITCZ Rainforest `Jungle`s & `Mangrove Swamp`s (`Z ≈ +5,350`)**, wrapping seamlessly into the Southern Hemisphere up to `±30,000,000` blocks.
  - **Maritime vs Continental Physics:** Oceans moderate coastal temperatures and supply maritime moisture to windward coasts (Westerlies `+X` in mid-latitudes, Trade Winds `-X` in tropics), while deep continental interiors and leeward mountain rain-shadows dry out into steppes, prairies, and interior deserts.

### Fixed
- **Eliminated Green Snowless Holes Inside Winter Biomes:** Capped Arctic Winter (`T0 < -0.45`) moisture strictly below `+0.25` (preventing vanilla `OverworldBiomeBuilder`'s `T0 + H4 -> Biomes.TAIGA` unfrozen green holes inside `snowy_taiga`) and removed high-frequency dither from temperature.
- **Eliminated Tiny Isolated `Dappled Forest` Dots in Open Fields:** Kept normal `T1` grasslands cleanly in `H1` (`>= -0.28`, pure `PLAINS`) and routed `dappled_forest` exclusively into broad (`~800–1,500`-block) regional autumn woodland provinces in the cool-autumn latitude belt.
- **Eliminated Green Donut Ring Around Snowy Volcano Bases:** Kept outer volcano flanks in their ambient planetary latitude climate so Arctic volcanoes rise seamlessly out of snowy taiga without a snowless green circle around their base.

> **Кратко на русском (`1.1.0+26.4.1`):** внедрена полноценная **планетарная симуляция сферического климата** (экватор ↔ полюса по оси `Z` с плавными волнами Россби, океанический и континентальный климат, пассаты и западные ветры): спавн (`Z ≈ 0`) находится в умеренном поясе, на **север (`-Z`)** климат закономерно холодает через осенние леса и хвойную тайгу к **Арктике (`Z ≈ -5650`)**, а на **юг (`+Z`)** теплеет через саванны и тропический пояс пустынь/бедлендов к **влажным экваториальным джунглям (`Z ≈ +5350`)**; полностью устранены зелёные бесснежные «дыры» внутри зимних лесов (`T0+H4`), убраны мелкие одиночные пятна пёстрого осеннего леса (`dappled_forest`) посреди полей и убрано зелёное кольцо у подножия снежных вулканов.

---

## [1.0.5+26.4.1] - 2026-12-23

### Fixed
- **Guaranteed Real Sandy Beaches & Natural Coastal Tree-Line Transition:** Added a dedicated `flmc:beach_sand_mask` density field wired directly into `geological_strata.json` (`sand` / `sandstone`, or `red_sand` in badlands) across gentle ocean shorelines, emerging islands, lake shores, and river sandbars (`Y ≈ 58..67`), paired with a smooth `Y = 63.2 -> 66.6` beach berm profile and peninsula-safe monotonic `contRouter`. Eliminates grass poking into ocean surf, eliminates the 35-block bald tree-less grass strip and straight contour tree wall behind coasts, and prevents inland peninsula hollows from turning into `minecraft:beach` with stranded shipwrecks.
- **Natural Forest / Open Plains Landscape Mosaic (No More Continent-Wide Dark Forests):** Combined regional moisture (`-10`) with a mesoscale (`-8`, `~350–700` block) woodland/clearing mosaic and open grassy river floodplains so open `plains`, `meadow`, and `flower_forest` clearings alternate naturally with oak/birch woods while dense `dark_forest` stays confined to compact deep-woodland pockets (`~8–14%` instead of `3,500`-block carpets).
- **S-Curve Meandering Rivers (No Straight Man-Made Canals):** Upgraded river coordinate warping to multi-scale valley bends (`-9`, `390` blocks) + classic sinuous S-curve oxbow meanders (`-7`, `118` blocks) + natural floodplain/estuary width modulation and sandy river-bend point-bars.

> **Кратко на русском (`1.0.5+26.4.1`):** вдоль всех пологих морских побережий, озёр и речных отмелей добавлена гарантированная генерация песчаных пляжей через `flmc:beach_sand_mask` и `geological_strata.json` (убрана трава у кромки прибоя, убрана 35-блочная лысая полоса с прямой как по линейке стеной леса и исключены песчаные «чаши» с кораблями внутри лесных полуостровов); «бесконечные тёмные леса» разбиты на живую природную мозаику открытых равнин, лугов, речных пойм и рощ (`~350–700` блоков); прямые как искусственный канал реки заменены на естественно извивающиеся меандрирующие русла с расширением в устьях.

---

## [1.0.4+26.4.1] - 2026-12-23

### Fixed
- **Eliminated Mountain Oversaturation & Repetitive "Mountain -> River/Ocean -> Mountain" Template:** Replaced continuous zero-crossing ridge blankets (`~70%` mountain coverage) with rare tectonic orogenic collision provinces (`firstOctave = -12`) and wide-spaced linear cordilleras (`-11`), reducing high mountains (`Y > 130`) to **~6–10% of continental land** while opening **~75%+ of continents** into broad plains, rolling hills, and forests. Expanded continent (`-12`) and major river (`-11`, `~2,000–3,200` block spacing) scales and spaced out stratovolcanoes (`2,400`-block cells) so terrain never repeats a monotonous cycle.
- **26.4.1-Aware 7-Zone Latitude Biome System (Fixed Autumn `dappled_forest` / Sakura `cherry_grove` / Snow Bullseyes & `ice_spikes` Mountains):**
  - Confined all white snow biomes strictly to true Polar Winter (`temp < -0.45`, `<14%` of land) and routed Boreal/Temperate high peaks (`Y > 154`) to rocky `E5` (`windswept_hills`, `windswept_gravelly_hills`, `windswept_forest`) instead of `E0/E1` snow — completely eliminating summer snow caps and concentric `snow -> cherry_grove -> orange dappled_forest -> green river` rings.
  - Added an evergreen conifer taiga buffer (`snowy_taiga` -> `taiga` / `old_growth_spruce/pine_taiga`, `H3/H4`) along the snowline (`temp in [-0.52 .. -0.26]`) so autumn `dappled_forest`, `cherry_grove`, deciduous forests, and savannas never touch snow.
  - Kept polar hills and mountains (`Y > 73`) out of `H0` (`< -0.35`) so `ice_spikes` only generates on flat polar lowlands and never climbs up mountainsides, and gave active volcanic cones geothermal warmth (`>= -0.34`) so lava-crater basalt volcanoes stay snow-free.
- **Vast `-13` Synoptic Climate Belts & Mild-Temperate Spawn Target:** Expanded climate wavelengths to `~12,000–16,000` blocks from Arctic snow to Hot desert and centered `spawn_target` in mild-temperate lowlands (`temp in [-0.08, +0.32]`).

> **Кратко на русском (`1.0.4+26.4.1`):** кардинально сокращено количество гор (высокие хребты теперь занимают всего `~6–10%` суши вместо бесконечного шаблона «гора -> снег -> река/океан -> гора», а `~75%+` материков — просторные равнины, леса и пологие холмы); масштаб континентов, рек и климатических поясов (`-13`, `~12 000–16 000` блоков) увеличен в 2–3 раза; полностью переработана таблица биомов под Minecraft `26.4.1` (убраны кольца «белый снег -> розовая сакура -> рыжий осенний лес `dappled_forest` -> зелёная река», убраны ледяные шипы `ice_spikes` со склонов гор, снег оставлен только в далёких зимних полярных широтах с хвойным таёжным буфером, а точка спавна перенесена в комфортный умеренный пояс).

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

[1.1.0+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.5...v1.1.0
[1.0.5+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.4...v1.0.5
[1.0.4+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.3...v1.0.4
[1.0.3+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.2...v1.0.3
[1.0.2+26.4.1]: https://github.com/pochemu-august/flmc/compare/v1.0.1...v1.0.2
[1.0.1+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
[1.0.0+26.4.1]: https://github.com/pochemu-august/flmc/releases/tag/v1.0.1
