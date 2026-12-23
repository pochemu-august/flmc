package dev.flmc.worldgen.density;

import dev.flmc.config.FlmcConfig;
import dev.flmc.worldgen.math.GeoMath;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.synth.Noise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe, strictly continuous multi-scale tectonic, hydrological, and real-world climatic Overworld model
 * for Minecraft 26.4.1.
 * <p>
 * Key invariants enforced by this model:
 * <ul>
 *   <li><b>Shoreline &amp; Aquifer Safety:</b> Continental dry land (outside explicit rivers, lakes, and swamps) never
 *   dips below {@code Y = 64.5}, while oceans, lakes, and rivers carve cleanly below {@code Y = 63}. A dedicated
 *   {@code aquiferSurface} ({@code surface - 18}) ensures {@code NoiseBasedAquifer} always uses global sea-level water
 *   ({@code Y = 63}) near shorelines and rivers without placing rectangular barrier dams or dry pits.</li>
 *   <li><b>Real-World Biome Zones:</b> Large synoptic temperature and humidity belts (~5,000–7,000 blocks) with
 *   elevation-aware erosion gating prevent biome confetti, prevent temperate/warm hills from turning into snow next to
 *   savanna/desert, and keep rivers frozen inside winter zones.</li>
 * </ul>
 */
public final class TectonicWorldModel {
	public static final float SEA_LEVEL = 63.0f;
	public static final float MIN_DRY_LAND_ELEVATION = 64.6f;

	private static final float MIN_WORLD_SURFACE_Y = -36.0f;
	private static final float MAX_WORLD_SURFACE_Y = 256.0f;
	private static final float PRELIMINARY_SURFACE_OFFSET = 5.0f;
	private static final float AQUIFER_SURFACE_OFFSET = 18.0f;
	private static final float TERRAIN_VERTICAL_DENSITY_SCALE = 1.0f / 28.0f;

	private static final double PLATE_WARP_BLOCKS = 125.0;
	private static final double SHORELINE_COVE_WARP_BLOCKS = 38.0;
	private static final double MOUNTAIN_WARP_BLOCKS = 85.0;
	private static final double RIVER_WARP_MACRO_BLOCKS = 390.0;
	private static final double RIVER_WARP_MEANDER_BLOCKS = 118.0;
	private static final double RIVER_WARP_FINE_BLOCKS = 30.0;

	private static final int L1_CACHE_SLOTS = 512;
	private static final int L1_CACHE_MASK = L1_CACHE_SLOTS - 1;
	private static final int HASH_PRIME_X = 73428767;
	private static final int HASH_PRIME_Z = 912931;

	private static final AtomicLong NEXT_MODEL_ID = new AtomicLong(1L);

	private static final ThreadLocal<TectonicColumn[]> COLUMN_CACHE = ThreadLocal.withInitial(() -> {
		TectonicColumn[] arr = new TectonicColumn[L1_CACHE_SLOTS];
		for (int i = 0; i < L1_CACHE_SLOTS; i++) {
			arr[i] = new TectonicColumn();
		}
		return arr;
	});

	private final long modelId;
	private final long volcanoSeed;

	// Macro plate tectonics, natural shoreline coves & oceanic island shield plateaus
	private final Noise warpXNoise;
	private final Noise warpZNoise;
	private final Noise shorelineCoveNoise;
	private final Noise macroContinentNoise;
	private final Noise regionalContinentNoise;
	private final Noise islandSwellNoise;
	private final Noise coastalCliffNoise;

	// Multi-octave hills, dunes, gullies, upland provinces, and micro-relief
	private final Noise uplandProvinceNoise;
	private final Noise uplandMeadowNoise;
	private final Noise rollingHillsNoise;
	private final Noise mesoscaleDetailNoise;
	private final Noise erosionGullyNoise;
	private final Noise microSurfaceNoise;

	// Rare tectonic orogenic provinces, linear cordillera spines, broad foothills, rocky ridgelines, and gullies
	private final Noise orogenyProvinceNoise;
	private final Noise mountainBeltNoise;
	private final Noise mountainProminenceNoise;
	private final Noise mountainRidgePrimary;
	private final Noise mountainRidgeSecondary;
	private final Noise mountainSpurNoise;
	private final Noise mountainErosionNoise;
	private final Noise foothillsNoise;

	// Stratovolcano radial gullies
	private final Noise volcanoRadialNoise;

	// Real-world macro synoptic latitude belts + regional woodland/grassland landscape mosaic
	private final Noise windAngleNoise;
	private final Noise temperatureSynopticNoise;
	private final Noise temperatureRegionalNoise;
	private final Noise humiditySynopticNoise;
	private final Noise humidityRegionalNoise;
	private final Noise forestMosaicNoise;
	private final Noise biomeEdgeDitherNoise;

	// Karst provinces
	private final Noise karstProvinceNoise;
	private final Noise mesaCaprockNoise;
	private final Noise coastalKarstHillNoise;

	// Hydrology (winding S-curve meandering rivers, lakes with sandy beaches/islands, lowland swamps)
	private final Noise riverWarpXNoise;
	private final Noise riverWarpZNoise;
	private final Noise riverMeanderXNoise;
	private final Noise riverMeanderZNoise;
	private final Noise riverNetworkNoise;
	private final Noise lakeBasinNoise;
	private final Noise lakeIslandNoise;
	private final Noise swampBasinNoise;

	// 3D rocky crags & rare mountain cave mouths
	private final Noise cliff3DNoise;
	private final Noise hillside3DNoise;
	private final Noise caveMouthGateNoise;

	/**
	 * Compiles a deterministic tectonic world model bound to the given {@link DensityFunction.CompileContext}.
	 */
	public TectonicWorldModel(DensityFunction.CompileContext ctx) {
		this.modelId = NEXT_MODEL_ID.getAndIncrement();
		RandomSource vRand = ctx.createRandom(Identifier.fromNamespaceAndPath("flmc", "volcano_cells"));
		this.volcanoSeed = vRand.nextLong();

		this.warpXNoise = createNoise(ctx, "warp_x", -10, 1.0, 0.55, 0.25);
		this.warpZNoise = createNoise(ctx, "warp_z", -10, 1.0, 0.55, 0.25);
		this.shorelineCoveNoise = createNoise(ctx, "shoreline_coves", -7, 1.0, 0.55, 0.25);

		// Broad Earth-scale continents (~6,000-10,000 blocks across) so the world isn't chopped into repeating strips
		this.macroContinentNoise = createNoise(ctx, "continent_macro", -12, 1.45, 0.85, 0.45);
		this.regionalContinentNoise = createNoise(ctx, "continent_regional", -10, 1.0, 0.55, 0.28);
		this.islandSwellNoise = createNoise(ctx, "island_swell", -9, 1.0, 0.45);
		this.coastalCliffNoise = createNoise(ctx, "coastal_cliffs", -9, 1.0, 0.55, 0.25);

		this.uplandProvinceNoise = createNoise(ctx, "upland_province", -10, 1.15, 0.50);
		this.uplandMeadowNoise = createNoise(ctx, "upland_meadow", -11, 1.20, 0.45);
		this.rollingHillsNoise = createNoise(ctx, "rolling_hills", -8, 1.0, 0.65, 0.38, 0.20);
		this.mesoscaleDetailNoise = createNoise(ctx, "mesoscale_detail", -6, 1.0, 0.62, 0.34, 0.18);
		this.erosionGullyNoise = createNoise(ctx, "erosion_gully", -6, 1.0, 0.55, 0.28);
		this.microSurfaceNoise = createNoise(ctx, "micro_surface", -4, 1.0, 0.48);

		// Rare tectonic collision provinces (-12) + wide-spaced cordillera belts (-11) -> mountains on ~8-10% of land!
		this.orogenyProvinceNoise = createNoise(ctx, "orogeny_province", -12, 1.25, 0.55);
		this.mountainBeltNoise = createNoise(ctx, "mountain_belt", -11, 1.30, 0.60, 0.28);
		this.mountainProminenceNoise = createNoise(ctx, "mountain_prominence", -11, 1.0, 0.5);
		this.mountainRidgePrimary = createNoise(ctx, "mountain_ridge_a", -8, 1.0, 0.55, 0.28);
		this.mountainRidgeSecondary = createNoise(ctx, "mountain_ridge_b", -7, 1.0, 0.52, 0.26);
		this.mountainSpurNoise = createNoise(ctx, "mountain_spur", -6, 1.0, 0.50, 0.24);
		this.mountainErosionNoise = createNoise(ctx, "mountain_erosion", -5, 1.0, 0.48);
		this.foothillsNoise = createNoise(ctx, "foothills", -7, 1.0, 0.60, 0.32, 0.16);

		this.volcanoRadialNoise = createNoise(ctx, "volcano_radial", -6, 1.0, 0.55, 0.25);

		// Broad Earth-scale climatic belts (-12 = 4096 blocks fundamental, sampled at 0.36 -> ~11,400-block full cycle,
		// ~1,400-2,200 blocks per climate zone: cohesive across whole maps yet reachable on 4,000-block expeditions!)
		this.windAngleNoise = createNoise(ctx, "wind_angle", -12, 1.0, 0.45);
		this.temperatureSynopticNoise = createNoise(ctx, "temperature_synoptic", -12, 1.45, 0.45);
		this.temperatureRegionalNoise = createNoise(ctx, "temperature_regional", -10, 1.0, 0.30);
		this.humiditySynopticNoise = createNoise(ctx, "humidity_synoptic", -12, 1.40, 0.50);
		this.humidityRegionalNoise = createNoise(ctx, "humidity_regional", -10, 1.0, 0.45);
		// Broad landscape-scale (~800-1,400 block) open plains / forest groves mosaic (zero tiny 25-block biome dots!)
		this.forestMosaicNoise = createNoise(ctx, "forest_mosaic", -9, 1.20, 0.45);
		this.biomeEdgeDitherNoise = createNoise(ctx, "biome_edge_dither", -5, 1.0, 0.45);

		this.karstProvinceNoise = createNoise(ctx, "karst_province", -10, 1.2, 0.65);
		this.mesaCaprockNoise = createNoise(ctx, "karst_mesa", -7, 1.0, 0.48);
		this.coastalKarstHillNoise = createNoise(ctx, "karst_coastal_hills", -7, 1.0, 0.45);

		// Wide-spaced major river watersheds (-11) with multi-scale valley bends (-9) and S-curve oxbow meanders (-7)!
		this.riverWarpXNoise = createNoise(ctx, "river_warp_x", -9, 1.1, 0.55, 0.25);
		this.riverWarpZNoise = createNoise(ctx, "river_warp_z", -9, 1.1, 0.55, 0.25);
		this.riverMeanderXNoise = createNoise(ctx, "river_meander_x", -7, 1.15, 0.50);
		this.riverMeanderZNoise = createNoise(ctx, "river_meander_z", -7, 1.15, 0.50);
		this.riverNetworkNoise = createNoise(ctx, "river_network", -11, 1.30, 0.28);
		this.lakeBasinNoise = createNoise(ctx, "lake_basin", -9, 1.1, 0.55);
		this.lakeIslandNoise = createNoise(ctx, "lake_islands", -7, 1.0, 0.50, 0.22);
		this.swampBasinNoise = createNoise(ctx, "swamp_basin", -9, 1.1, 0.55);

		this.cliff3DNoise = createNoise(ctx, "cliff_3d", -5, 1.0, 0.52, 0.24);
		this.hillside3DNoise = createNoise(ctx, "hillside_3d", -5, 1.0, 0.45);
		this.caveMouthGateNoise = createNoise(ctx, "cave_mouth_gate", -7, 1.1, 0.5);
	}

	private static Noise createNoise(DensityFunction.CompileContext ctx, String name, int firstOctave, double... amplitudes) {
		RandomSource rnd = ctx.createRandom(Identifier.fromNamespaceAndPath("flmc", name));
		return NormalNoise.createParity(firstOctave, amplitudes).create(rnd);
	}

	/**
	 * Clears the calling thread's primitive 2D column cache slots.
	 */
	public static void clearThreadCache() {
		TectonicColumn[] slots = COLUMN_CACHE.get();
		for (TectonicColumn slot : slots) {
			slot.clear();
		}
	}

	/**
	 * Samples (or retrieves from the thread-local L1 cache) all 2D tectonic and climate fields at {@code (blockX, blockZ)}.
	 */
	public TectonicColumn sampleColumn(int blockX, int blockZ) {
		TectonicColumn[] slots = COLUMN_CACHE.get();
		int idx = ((blockX * HASH_PRIME_X) ^ (blockZ * HASH_PRIME_Z)) & L1_CACHE_MASK;
		TectonicColumn col = slots[idx];
		if (col.modelId == this.modelId && col.blockX == blockX && col.blockZ == blockZ) {
			return col;
		}
		computeColumn(blockX, blockZ, col);
		col.modelId = this.modelId;
		col.blockX = blockX;
		col.blockZ = blockZ;
		return col;
	}

	private float sampleMacroPlateField(double blockX, double blockZ, float invContScale) {
		double sx = blockX * invContScale;
		double sz = blockZ * invContScale;
		double wx = sx + this.warpXNoise.get(sx * 0.42, sz * 0.42) * PLATE_WARP_BLOCKS
			+ this.shorelineCoveNoise.get(sx * 0.72, sz * 0.72) * SHORELINE_COVE_WARP_BLOCKS;
		double wz = sz + this.warpZNoise.get(sx * 0.42, sz * 0.42) * PLATE_WARP_BLOCKS
			+ this.shorelineCoveNoise.get(sx * 0.72 + 310.0, sz * 0.72 - 240.0) * SHORELINE_COVE_WARP_BLOCKS;

		float macro = this.macroContinentNoise.get(wx * 0.38, wz * 0.38);
		float regional = this.regionalContinentNoise.get(wx * 0.48, wz * 0.48);
		return GeoMath.clampFinite(macro * 1.12f + regional * 0.34f + 0.10f, -1.15f, 1.0f, 0.0f);
	}

	private float sampleContinentField(double blockX, double blockZ, float invContScale) {
		float plateCont = sampleMacroPlateField(blockX, blockZ, invContScale);
		if (plateCont < -0.24f) {
			double sx = blockX * invContScale;
			double sz = blockZ * invContScale;
			float swell = this.islandSwellNoise.get(sx * 0.58, sz * 0.58);
			float islandShield = GeoMath.smootherstep(0.42f, 0.90f, swell);
			float deepOceanFactor = GeoMath.smootherstep(-0.24f, -0.62f, plateCont);
			plateCont += islandShield * deepOceanFactor * 0.60f;
		}
		return GeoMath.clampFinite(plateCont, -1.15f, 1.0f, 0.0f);
	}

	/**
	 * Rare tectonic collision mountain barrier: active ONLY along linear cordilleras inside active orogenic provinces
	 * (~8-11% of continental land), leaving ~75-80% of continents as broad plains, rolling hills, and forests!
	 */
	private float sampleMountainBarrier(double blockX, double blockZ, float cont) {
		if (cont < 0.02f) {
			return 0.0f;
		}
		double wx = blockX + this.warpXNoise.get(blockX * 0.48, blockZ * 0.48) * MOUNTAIN_WARP_BLOCKS;
		double wz = blockZ + this.warpZNoise.get(blockX * 0.48, blockZ * 0.48) * MOUNTAIN_WARP_BLOCKS;

		float province = this.orogenyProvinceNoise.get(wx * 0.34, wz * 0.34);
		float provinceGate = GeoMath.smootherstep(0.12f, 0.38f, province);
		if (provinceGate <= 0.001f) {
			return 0.0f;
		}

		float beltRaw = this.mountainBeltNoise.get(wx * 0.40, wz * 0.40);
		float foldBelt = GeoMath.roundedRidge(beltRaw, 1.22f);
		float cordilleraSpine = GeoMath.smootherstep(0.72f, 0.96f, foldBelt);
		float inlandGate = GeoMath.smootherstep(0.06f, 0.28f, cont);
		return provinceGate * cordilleraSpine * inlandGate;
	}

	/**
	 * Calibrates raw synoptic multi-octave Perlin climate noise onto [-0.98, +0.98] so Temperate & Warm-Temperate
	 * heartlands dominate (~36-42%), Boreal & Warm Subtropical form broad transitional zones (~18-28% each),
	 * and true Arctic Polar snow (< -0.45) & Hot Desert (>= +0.55) occupy realistic ~6-14% extremes.
	 */
	private static float calibrateRealWorldTemperature(float rawTemp) {
		float t = GeoMath.clampFinite(rawTemp, -1.5f, 1.5f, 0.0f) * 1.34f - 0.08f;
		float eased = t - 0.12f * (float) Math.sin(Math.clamp(t - 0.025f, -0.46f, 0.46f) * (Math.PI / 0.92));
		return GeoMath.clampFinite(0.98f * (float) Math.tanh(eased), -1.0f, 1.0f, 0.0f);
	}

	/**
	 * Calibrates raw synoptic humidity + rain-shadow onto [-0.96, +0.96] so dry deserts/plains, moderate forests,
	 * and lush humid jungles/old-growth taigas all form large, well-proportioned regional belts.
	 */
	private static float calibrateRealWorldHumidity(float rawHumidity) {
		float scaled = GeoMath.clampFinite(rawHumidity, -1.5f, 1.5f, 0.0f) * 1.40f;
		return GeoMath.clampFinite(0.96f * (float) Math.tanh(scaled), -1.0f, 1.0f, 0.0f);
	}

	private void computeColumn(int blockX, int blockZ, TectonicColumn out) {
		FlmcConfig cfg = FlmcConfig.get();
		float invContScale = 1.0f / cfg.continentScale;
		float invClimScale = 1.0f / cfg.climateScale;

		double x = (double) blockX;
		double z = (double) blockZ;

		// 1. Continents & Strict Sea-Level Shoreline Separation
		// Exact coastline sits at cont == 0.0:
		//   cont < 0.0  -> Ocean / Bay (bed descends cleanly below Y = 62 -> 52 -> 24 -> -10)
		//   cont == 0.0 -> Exact Sea Level (Y = 63.0)
		//   cont > 0.0  -> Continental Land (strictly >= Y = 64.6 outside explicit rivers, lakes, and swamps!)
		float macroPlateCont = sampleMacroPlateField(x, z, invContScale);
		float cont = sampleContinentField(x, z, invContScale);

		// Multi-octave 2D hillock, dune, gully, and micro-relief signals
		float rolling = this.rollingHillsNoise.get(x * 0.75, z * 0.75);
		float mesoDetail = this.mesoscaleDetailNoise.get(x * 0.88, z * 0.88);
		float gullyCrest = GeoMath.craggyRidge(this.erosionGullyNoise.get(x * 0.74, z * 0.74), 1.28f);
		float microDetail = this.microSurfaceNoise.get(x * 0.72, z * 0.72);

		// Gentle beach foreshore ripples + back-beach coastal dunes (active behind the sandy foreshore so the beach itself
		// slopes naturally from Y = 63.2 at the water's edge up to Y = 66.5 at the wavy dune/forest border!)
		float beachSandRipples = (0.5f + 0.5f * microDetail) * 0.65f + (0.5f + 0.5f * mesoDetail) * 0.55f;
		float positiveCoastalDunes = (0.5f + 0.5f * rolling) * 2.8f
			+ (0.5f + 0.5f * mesoDetail) * 1.9f
			+ gullyCrest * 1.5f
			+ (0.5f + 0.5f * microDetail) * 0.8f;

		// Continuous bathymetry & gentle beach berm curve anchored strictly at Y = 63.0 when cont == 0.0:
		float abyssalToShelf = GeoMath.smootherstep(-1.05f, -0.44f, cont) * 34.0f;      // -11 -> +23
		float shelfToNearshore = GeoMath.smootherstep(-0.46f, -0.06f, cont) * 32.5f;    // +23 -> +55.5
		float nearshoreToWaterline = GeoMath.smootherstep(-0.075f, 0.003f, cont) * 7.8f;// +55.5 -> +63.3 (crosses 63.0 right at cont == 0.0)
		float beachBermSlope = GeoMath.smootherstep(0.001f, 0.022f, cont) * 2.9f;       // +63.3 -> +66.2 across the 15-22 block sandy beach!
		float coastalPlainRise = GeoMath.smootherstep(0.018f, 0.24f, cont) * 4.6f;      // +66.2 -> +70.8
		float deepInteriorRise = GeoMath.smootherstep(0.20f, 0.88f, cont) * 10.2f;      // +70.8 -> +81.0
		float smoothBase = -11.0f + abyssalToShelf + shelfToNearshore + nearshoreToWaterline + beachBermSlope + coastalPlainRise + deepInteriorRise;

		// Occasional rocky coastal headlands (~16% of coasts; ~84% of coasts are golden sandy beaches!)
		float cliffRaw = this.coastalCliffNoise.get(x * 0.55, z * 0.55);
		float mountainBarrier = sampleMountainBarrier(x, z, cont);
		float headlandCoastEnvelope = GeoMath.smootherstep(-0.004f, 0.055f, cont)
			* (1.0f - GeoMath.smootherstep(0.14f, 0.42f, cont));
		float cliffStrength = GeoMath.smootherstep(0.45f, 0.76f, cliffRaw + mountainBarrier * 0.35f);
		float coastalCliffMask = cliffStrength * headlandCoastEnvelope;
		float headlandAdd = coastalCliffMask * (13.0f + Math.max(0.0f, cliffRaw) * 11.0f + mesoDetail * 2.0f);

		// Underwater bathymetric undulation fades out approaching cont = -0.03 so shallow water stays < 61.5
		float underwaterDetailMask = 1.0f - GeoMath.smootherstep(-0.16f, -0.03f, cont);
		float oceanFloorRelief = rolling * 2.6f * underwaterDetailMask;

		// Regional hilliness modulation: vast flat/gently-rolling plains (Y ~ 66..78) alternate naturally with
		// scenic rolling hill country (Y ~ 78..102), while dunes start right behind the sandy foreshore (cont > 0.022)!
		float hilliness = 0.38f + 0.62f * GeoMath.smootherstep(-0.22f, 0.46f, this.uplandProvinceNoise.get(x * 0.48, z * 0.48));
		float foreshoreRippleGate = GeoMath.smootherstep(0.002f, 0.014f, cont);
		float backBeachDuneGate = GeoMath.smootherstep(0.014f, 0.065f, cont);
		float inlandDepthGate = GeoMath.smootherstep(0.09f, 0.42f, cont);
		float inlandExtraRelief = inlandDepthGate * (
			hilliness * (rolling * 5.8f + (gullyCrest - 0.42f) * 4.4f)
			+ mesoDetail * 2.2f
			+ microDetail * 0.75f
		);
		float rawLandElev = smoothBase + headlandAdd
			+ foreshoreRippleGate * beachSandRipples
			+ backBeachDuneGate * positiveCoastalDunes
			+ inlandExtraRelief;

		// Enforce strict dry-land floor: >= 63.75 right on the beach foreshore (cont > 0.008) rising to >= 64.8 inland
		float strictDryLandGate = GeoMath.smootherstep(0.006f, 0.032f, cont);
		float minShoreFloor = GeoMath.lerp(63.75f, MIN_DRY_LAND_ELEVATION + 0.2f, GeoMath.smootherstep(0.012f, 0.055f, cont));
		float dryLandProtected = GeoMath.softMax(rawLandElev, minShoreFloor, 0.85f);
		float baseElev = GeoMath.lerp(rawLandElev + oceanFloorRelief, dryLandProtected, strictDryLandGate);

		// 2. Rare, Grand Multi-Octave Cordillera Mountain Chains (only ~8-11% of land, Y ~ 165-222, max <= 232)
		double mwx = x + this.warpXNoise.get(x * 0.75, z * 0.75) * MOUNTAIN_WARP_BLOCKS;
		double mwz = z + this.warpZNoise.get(x * 0.75, z * 0.75) * MOUNTAIN_WARP_BLOCKS;

		float foothillGate = GeoMath.smootherstep(0.02f, 0.42f, mountainBarrier) * GeoMath.smootherstep(0.04f, 0.18f, cont);
		float foothillWave = 0.5f + 0.5f * this.foothillsNoise.get(mwx * 0.72, mwz * 0.72);
		float foothillErosion = (0.65f + 0.35f * gullyCrest) * foothillWave;
		float foothillAdd = foothillGate * (7.0f + 21.0f * foothillErosion + mesoDetail * 2.8f) * cfg.mountainHeightScale;

		float r1 = GeoMath.craggyRidge(this.mountainRidgePrimary.get(mwx * 0.64, mwz * 0.64), 1.24f);
		float r2 = GeoMath.craggyRidge(this.mountainRidgeSecondary.get(mwx * 1.12 + 240.0, mwz * 1.12 - 170.0), 1.28f);
		float spurs = GeoMath.craggyRidge(this.mountainSpurNoise.get(x * 0.88, z * 0.88), 1.32f);
		float flankGully = GeoMath.craggyRidge(this.mountainErosionNoise.get(x * 0.82, z * 0.82), 1.35f);

		float rawAlpine = r1 * 0.56f + (r1 * r2) * 0.25f + (r1 * spurs) * 0.14f + (r1 * flankGully) * 0.09f;
		float midSlopeMask = rawAlpine * (1.0f - rawAlpine) * 4.0f;
		float erodedAlpine = Math.max(0.0f, rawAlpine - midSlopeMask * (1.0f - flankGully) * 0.14f);
		float shapedAlpine = erodedAlpine / (1.0f + 0.20f * erodedAlpine);

		float prominenceRaw = this.mountainProminenceNoise.get(x * 0.55, z * 0.55);
		float superPeakBonus = GeoMath.smootherstep(0.30f, 0.78f, prominenceRaw) * 28.0f;

		float alpineEnvelope = GeoMath.smootherstep(0.14f, 0.72f, mountainBarrier);
		float alpineAmplitude = (112.0f + superPeakBonus) * cfg.mountainHeightScale;
		float mountainAdd = foothillAdd + alpineEnvelope * (shapedAlpine * alpineAmplitude + mesoDetail * 3.2f + microDetail * 1.1f);

		float elevWithMountains = GeoMath.softMin(baseElev + mountainAdd, cfg.maxMountainElevation, 12.0f);

		// 3 & 4. Spherical Planetary Latitude, Oceanity, Prevailing Coriolis Winds & Atmospheric Hadley/Ferrel Cells!
		//   - Spawn (Z = 0) sits at Mid-Latitude ~46 deg N (Mild Temperate Plains, Meadows & Oak/Birch Forests).
		//   - North (-Z) cools progressively: Autumn Woods -> Boreal Pine/Spruce Taiga -> Snowy Taiga -> Arctic Polar Winter.
		//   - South (+Z) warms progressively: Warm Subtropics -> Horse-Latitude Deserts & Badlands -> Equatorial ITCZ Jungles.
		//   - Beyond Pole / Equator, spherical cosine wraps seamlessly across hemispheres up to +-30,000,000 blocks.
		double poleToEq = Math.max(4000.0, (double) cfg.planetPoleToEquatorBlocks * (double) cfg.climateScale);
		double rossbyShift = this.temperatureSynopticNoise.get(x * 0.28, z * 0.28) * (0.072 * poleToEq)
			+ this.temperatureRegionalNoise.get(x * 0.32, z * 0.32) * (0.018 * poleToEq);
		double fullMeridianCycle = (z + rossbyShift) / (2.0 * poleToEq);
		fullMeridianCycle -= Math.floor(fullMeridianCycle);
		double theta = 0.515 * Math.PI + 2.0 * Math.PI * fullMeridianCycle;
		// s = -cos(theta) in [-1, +1]: -1.0 at North/South Poles, 0.0 at 45 deg Mid-Latitude (Z ~ 0), +1.0 at Equator!
		float latS = (float) (-Math.cos(theta));
		// Normalized colatitude u in [0, 1]: 0.0 at Equator, 0.25 at Horse Latitudes (30 deg), 0.50 at Temperate, 1.0 at Poles
		float latU = 0.5f * (1.0f - latS);

		// Oceanity: 1.0 over oceans & shorelines (mild maritime climate + ocean moisture), 0.0 deep inside continents
		float oceanity = 1.0f - GeoMath.smootherstep(-0.08f, 0.50f, cont);

		// Orographic Rain Shadow driven by prevailing planetary Coriolis winds (Westerlies +X in mid-latitudes,
		// Trade Winds -X in tropics) modulated gently by synoptic eddies
		float rainShadow = 0.0f;
		if (cfg.enableRainShadow && cont > -0.15f) {
			float tradeToWesterly = GeoMath.smootherstep(0.28f, 0.44f, latU);
			float baseWindAngle = cfg.enablePlanetaryLatitude
				? GeoMath.lerp((float) Math.PI, 0.0f, tradeToWesterly) + this.windAngleNoise.get(x * 0.32, z * 0.32) * 0.55f
				: this.windAngleNoise.get(x * 0.40, z * 0.40) * (float) Math.PI;
			double ux = Math.cos(baseWindAngle);
			double uz = Math.sin(baseWindAngle);

			float assumedInland = Math.max(cont, 0.20f);
			float b1 = sampleMountainBarrier(x - ux * 180.0, z - uz * 180.0, assumedInland);
			float b2 = sampleMountainBarrier(x - ux * 380.0, z - uz * 380.0, assumedInland);
			float b3 = sampleMountainBarrier(x - ux * 600.0, z - uz * 600.0, assumedInland);
			float upwindWall = Math.max(b1, Math.max(b2 * 0.92f, b3 * 0.80f));

			float aheadBarrier = sampleMountainBarrier(x + ux * 110.0, z + uz * 110.0, assumedInland);
			float windwardSlope = aheadBarrier - b1;

			float leewardDry = Math.max(0.0f, upwindWall - mountainBarrier * 0.65f) * 0.56f;
			float windwardWet = Math.max(0.0f, windwardSlope) * 0.48f;
			rainShadow = GeoMath.clampFinite((windwardWet - leewardDry) * cfg.rainShadowStrength, -0.48f, 0.34f, 0.0f);
		}

		// Atmospheric Hadley/Ferrel/Polar moisture belts + Maritime evaporation + Broad (~900-1,400 block) Plains/Woods mosaic
		double cwx = (x + this.warpXNoise.get(x * 0.35, z * 0.35) * 110.0) * invClimScale;
		double cwz = (z + this.warpZNoise.get(x * 0.35, z * 0.35) * 110.0) * invClimScale;
		double fwx = x + this.warpXNoise.get(x * 0.50, z * 0.50) * 70.0;
		double fwz = z + this.warpZNoise.get(x * 0.50, z * 0.50) * 70.0;

		float zonalMoisture = 0.0f;
		if (cfg.enablePlanetaryLatitude) {
			float equatorialITCZ = (1.0f - GeoMath.smootherstep(0.02f, 0.17f, latU)) * 0.42f;
			float horseLatitudeDry = GeoMath.smootherstep(0.09f, 0.20f, latU)
				* (1.0f - GeoMath.smootherstep(0.28f, 0.42f, latU)) * (-0.36f);
			float borealStormWet = GeoMath.smootherstep(0.58f, 0.72f, latU)
				* (1.0f - GeoMath.smootherstep(0.88f, 0.97f, latU)) * 0.22f;
			zonalMoisture = equatorialITCZ + horseLatitudeDry + borealStormWet;
		}
		float maritimeMoisture = (oceanity - 0.44f) * 0.34f;
		float broadLandscapeMosaic = this.humidityRegionalNoise.get(cwx * 0.40, cwz * 0.40) * 0.30f
			+ this.forestMosaicNoise.get(fwx * 0.42, fwz * 0.42) * 0.38f;
		float rawHumidity = zonalMoisture + maritimeMoisture + broadLandscapeMosaic + rainShadow * 0.58f - 0.05f;
		float synopticVeg = calibrateRealWorldHumidity(rawHumidity);

		// Planetary Solar Temperature + Ocean Thermal Moderation + Dry-Sky Subtropical Desert Heating (ZERO high-freq dither!)
		float baseClimateTemp;
		if (cfg.enablePlanetaryLatitude) {
			float polarToSubarctic = GeoMath.smootherstep(-1.00f, -0.86f, latS) * 0.42f;
			float subarcticToBoreal = GeoMath.smootherstep(-0.88f, -0.32f, latS) * 0.29f;
			float temperateBelt = GeoMath.smootherstep(-0.38f, 0.82f, latS) * 0.32f;
			float tropicalBelt = GeoMath.smootherstep(0.76f, 1.00f, latS) * 0.30f;
			float solarTemp = -0.84f + polarToSubarctic + subarcticToBoreal + temperateBelt + tropicalBelt;

			// Maritime thermal inertia moderates mid-latitude & subtropical coasts while leaving polar seas frozen (< -0.48)
			float maritimeThermalGate = 1.0f - GeoMath.smootherstep(-0.36f, -0.54f, solarTemp);
			float maritimeTempMod = oceanity * maritimeThermalGate * (-solarTemp * 0.09f);

			// Clear-sky radiative heating in dry Subtropics/Horse-Latitudes heats arid interiors into T4 Desert & Badlands (>= +0.56),
			// while cloudy wet Equatorial ITCZ stays in T3 (+0.38..+0.50) for lush Rainforest Jungles & Mangrove Swamps!
			float tropicalSunGate = GeoMath.smootherstep(0.72f, 0.92f, latS);
			float clearDrySky = 1.0f - GeoMath.smootherstep(-0.12f, 0.22f, synopticVeg);
			float aridSolarHeat = tropicalSunGate * clearDrySky * 0.42f;

			baseClimateTemp = GeoMath.clampFinite(solarTemp + maritimeTempMod + aridSolarHeat, -1.0f, 1.0f, 0.0f);
		} else {
			float synopticTemp = this.temperatureSynopticNoise.get(cwx * 0.36, cwz * 0.36) * 0.90f
				+ this.temperatureRegionalNoise.get(cwx * 0.40, cwz * 0.40) * 0.14f;
			baseClimateTemp = calibrateRealWorldTemperature(synopticTemp);
		}

		// 5. Stratovolcanoes
		float volcanoProx = 0.0f;
		float volcanoCrater = 0.0f;
		float volcanoTargetElev = -1000.0f;
		if (cfg.enableVolcanoes) {
			VolcanoSample vs = sampleStratovolcano(x, z, baseElev, invContScale, cfg.volcanoFrequency, cfg.maxMountainElevation);
			volcanoProx = vs.proximity;
			volcanoCrater = vs.craterMask;
			volcanoTargetElev = vs.targetElevation;
		}

		float preKarstElev = elevWithMountains;
		if (volcanoProx > 0.001f) {
			float blend = GeoMath.smootherstep(0.0f, 0.36f, volcanoProx);
			float combined = GeoMath.softMax(elevWithMountains, volcanoTargetElev, 14.0f);
			if (volcanoCrater > 0.001f) {
				combined = GeoMath.lerp(combined, volcanoTargetElev, GeoMath.smootherstep(0.0f, 0.55f, volcanoCrater));
			}
			preKarstElev = GeoMath.lerp(elevWithMountains, combined, blend);
		}

		// 6. Karst Mesas & Shallow-Bay Coastal Hills (strictly aligned with hot-arid / humid-coastal climate belts!)
		float aridKarstMask = 0.0f;
		float humidKarstMask = 0.0f;
		float karstAdd = 0.0f;
		if (cfg.enableKarst && volcanoProx < 0.05f && mountainBarrier < 0.38f) {
			float kp = this.karstProvinceNoise.get(x * 0.52, z * 0.52);
			float provinceGate = GeoMath.smootherstep(0.32f, 0.64f, kp)
				* (1.0f - GeoMath.smootherstep(0.22f, 0.38f, mountainBarrier));

			if (provinceGate > 0.001f) {
				// Arid mesas ONLY in genuinely hot & dry regions (baseClimateTemp > 0.42, synopticVeg < -0.18)
				float aridGate = provinceGate
					* GeoMath.smootherstep(0.18f, 0.36f, macroPlateCont)
					* GeoMath.smootherstep(0.38f, 0.58f, baseClimateTemp)
					* GeoMath.smootherstep(-0.12f, -0.32f, synopticVeg);

				if (aridGate > 0.001f) {
					float mesaRaw = 0.5f + 0.5f * this.mesaCaprockNoise.get(x * 0.56, z * 0.56);
					float erodedRim = mesaRaw + mesoDetail * 0.05f;
					float talusApron = GeoMath.smootherstep(0.36f, 0.58f, erodedRim) * 11.0f;
					float midBench = GeoMath.smootherstep(0.56f, 0.68f, erodedRim) * 13.0f;
					float caprockTop = GeoMath.smootherstep(0.68f, 0.80f, erodedRim) * 12.0f + microDetail * 0.6f;
					karstAdd += aridGate * (talusApron + midBench + caprockTop) * cfg.karstIntensity;
					aridKarstMask = aridGate * GeoMath.smootherstep(0.42f, 0.66f, erodedRim);
				}

				float shallowCoastBand = GeoMath.smootherstep(0.015f, 0.075f, cont)
					* (1.0f - GeoMath.smootherstep(0.14f, 0.28f, cont));
				float humidGate = provinceGate
					* shallowCoastBand
					* GeoMath.smootherstep(-0.08f, 0.18f, baseClimateTemp)
					* GeoMath.smootherstep(0.08f, 0.32f, synopticVeg);

				if (humidGate > 0.001f) {
					float hillRaw = 0.5f + 0.5f * this.coastalKarstHillNoise.get(x * 0.62, z * 0.62);
					float clusterMod = 0.5f + 0.5f * this.mesaCaprockNoise.get(x * 0.48, z * 0.48);
					float hVal = hillRaw * (0.65f + 0.38f * clusterMod);
					float shelfPedestal = GeoMath.smootherstep(0.32f, 0.56f, hVal) * 10.0f;
					float limestoneCrown = GeoMath.smootherstep(0.54f, 0.78f, hVal) * (16.0f + 14.0f * clusterMod) + mesoDetail * 1.5f;
					karstAdd += humidGate * (shelfPedestal + limestoneCrown) * cfg.karstIntensity;
					humidKarstMask = humidGate * GeoMath.smootherstep(0.44f, 0.68f, hVal);
				}
			}
		}

		float preHydroElev = preKarstElev + karstAdd;

		// 7. Naturally Winding S-Curve Meandering Rivers (multi-scale valley bends + oxbow meanders, zero straight canals!)
		float riverScaleInv = 1.0f / cfg.riverScale;
		double rwx = x * riverScaleInv
			+ this.riverWarpXNoise.get(x * 0.45, z * 0.45) * RIVER_WARP_MACRO_BLOCKS
			+ this.riverMeanderXNoise.get(x * 0.68, z * 0.68) * RIVER_WARP_MEANDER_BLOCKS
			+ this.mesoscaleDetailNoise.get(x * 0.85, z * 0.85) * RIVER_WARP_FINE_BLOCKS;
		double rwz = z * riverScaleInv
			+ this.riverWarpZNoise.get(x * 0.45, z * 0.45) * RIVER_WARP_MACRO_BLOCKS
			+ this.riverMeanderZNoise.get(x * 0.68 + 190.0, z * 0.68 - 140.0) * RIVER_WARP_MEANDER_BLOCKS
			+ this.mesoscaleDetailNoise.get(x * 0.85 - 120.0, z * 0.85 + 210.0) * RIVER_WARP_FINE_BLOCKS;

		float signedRiver = this.riverNetworkNoise.get(rwx * 0.38, rwz * 0.38);
		float riverSignal = Math.abs(signedRiver);
		float riverLandGate = GeoMath.smootherstep(-0.03f, 0.045f, cont)
			* (1.0f - GeoMath.smootherstep(0.08f, 0.35f, volcanoProx));

		float postHydroElev = preHydroElev;
		float riverChannelMask = 0.0f;
		float valleyInfluence = 0.0f;
		float riverSandbarMask = 0.0f;

		if (riverLandGate > 0.001f) {
			float mountainRelief = GeoMath.clamp01((preHydroElev - 72.0f) / 95.0f);
			float valleyThreshold = 0.028f + 0.044f * mountainRelief;
			if (riverSignal < valleyThreshold) {
				float vt = riverSignal / valleyThreshold;
				float uProfile = GeoMath.smootherstep(0.0f, 1.0f, vt);
				valleyInfluence = (1.0f - uProfile) * riverLandGate;
				float valleyFloorTarget = 65.2f + mountainRelief * 2.5f + (0.5f + 0.5f * microDetail) * 0.6f;
				if (postHydroElev > valleyFloorTarget) {
					postHydroElev = GeoMath.lerp(postHydroElev, valleyFloorTarget, valleyInfluence);
				}
			}

			// Organic river width variation: wider in flat lowland floodplains & coastal estuaries, narrower in uplands
			float estuaryWiden = 0.32f * (1.0f - GeoMath.smootherstep(0.0f, 0.075f, Math.max(0.0f, cont)));
			float widthMod = 0.82f + 0.34f * (0.5f + 0.5f * rolling) + estuaryWiden;
			float channelThreshold = (0.0080f + 0.0022f * (1.0f - mountainRelief)) * widthMod;
			if (riverSignal < channelThreshold) {
				float ct = riverSignal / channelThreshold;
				float bedProfile = 1.0f - GeoMath.smootherstep(0.0f, 1.0f, ct);
				float riverBedY = 56.5f + 1.2f * mountainRelief;
				postHydroElev = GeoMath.lerp(postHydroElev, GeoMath.softMin(postHydroElev, riverBedY, 2.0f), bedProfile * riverLandGate);
				float inlandBiomeGate = GeoMath.smootherstep(0.01f, 0.08f, cont);
				riverChannelMask = bedProfile * inlandBiomeGate * (1.0f - GeoMath.smootherstep(0.15f, 0.40f, volcanoProx));
			}

			// Natural sandy point-bars along gentle meandering river bends
			float barZone = 1.0f - GeoMath.smootherstep(channelThreshold * 0.55f, channelThreshold * 1.45f, riverSignal);
			float bendBarSelect = GeoMath.smootherstep(0.02f, 0.38f, mesoDetail);
			riverSandbarMask = barZone * bendBarSelect * riverLandGate * (1.0f - mountainRelief);
		}

		// 8. Large Inland Lakes (strictly inland cont > 0.18, clean water bowl below Y = 61, emerging islands >= Y = 65)
		float lakeMask = 0.0f;
		if (cfg.lakeFrequency > 0.01f) {
			float lakeDomainGate = GeoMath.smootherstep(0.18f, 0.30f, cont)
				* (1.0f - GeoMath.smootherstep(0.10f, 0.24f, mountainBarrier))
				* (1.0f - GeoMath.smootherstep(0.02f, 0.12f, volcanoProx))
				* (1.0f - GeoMath.smootherstep(0.05f, 0.22f, valleyInfluence))
				* (1.0f - GeoMath.smootherstep(0.04f, 0.16f, aridKarstMask));

			if (lakeDomainGate > 0.001f) {
				float lb = this.lakeBasinNoise.get(x * 0.56, z * 0.56);
				float lakeThresh = 0.55f - 0.10f * (cfg.lakeFrequency - 1.0f);
				float lakeGate = GeoMath.smootherstep(lakeThresh, lakeThresh + 0.20f, lb) * lakeDomainGate;

				if (lakeGate > 0.001f) {
					float deepFactor = GeoMath.smootherstep(lakeThresh + 0.03f, lakeThresh + 0.24f, lb);
					float lakeBed = GeoMath.lerp(59.0f, 49.0f, deepFactor) + mesoDetail * 1.0f;

					float islandRaw = this.lakeIslandNoise.get(x * 0.80, z * 0.80);
					float islandMound = GeoMath.smootherstep(0.32f, 0.68f, islandRaw) * deepFactor;
					float targetY = GeoMath.lerp(lakeBed, 66.8f + Math.max(0.0f, islandRaw) * 3.2f, islandMound);

					postHydroElev = GeoMath.lerp(postHydroElev, targetY, lakeGate);
					lakeMask = lakeGate * (1.0f - islandMound);
				}
			}
		}

		// 9. Lowland Swamps (dedicated humid temperate/warm flat basins)
		float swampDomainGate = GeoMath.smootherstep(0.04f, 0.13f, cont)
			* (1.0f - GeoMath.smootherstep(0.38f, 0.52f, cont))
			* (1.0f - GeoMath.smootherstep(0.03f, 0.10f, mountainBarrier))
			* (1.0f - GeoMath.smootherstep(0.02f, 0.10f, volcanoProx))
			* (1.0f - GeoMath.smootherstep(0.08f, 0.25f, lakeMask))
			* (1.0f - GeoMath.smootherstep(0.02f, 0.10f, aridKarstMask))
			* GeoMath.smootherstep(-0.14f, 0.08f, baseClimateTemp)
			* GeoMath.smootherstep(0.14f, 0.34f, synopticVeg);

		float swampMask = 0.0f;
		if (swampDomainGate > 0.001f) {
			float sb = this.swampBasinNoise.get(x * 0.56, z * 0.56);
			swampMask = GeoMath.smootherstep(0.34f, 0.58f, sb) * swampDomainGate;
			if (swampMask > 0.001f) {
				float marshY = 62.8f + rolling * 0.7f + microDetail * 0.35f;
				postHydroElev = GeoMath.lerp(postHydroElev, marshY, swampMask * 0.85f);
			}
		}

		float finalSurfaceY = GeoMath.clampFinite(postHydroElev, MIN_WORLD_SURFACE_Y, MAX_WORLD_SURFACE_Y, SEA_LEVEL);

		// 10. Real-World Planetary Biome Router (zero winter holes, zero green volcano base rings, zero isolated autumn dots!):
		//   - Keep outer volcano flanks in the true ambient latitude climate so snowy volcanoes rise seamlessly out of snowy taiga!
		float tempRouter = baseClimateTemp;

		// Moisture & Vegetation Coherence Rules:
		//   1. Open grassy river floodplains in temperate/warm valleys.
		//   2. Conifer Taiga Snowline Buffer (temp in [-0.55 .. -0.24]): holds moisture in H3 ([+0.14 .. +0.25]) so
		//      Snowy Plains -> Snowy Taiga -> Spruce/Pine Taiga transitions cleanly with zero broadleaf/savanna collisions.
		//   3. CRITICAL T0 Winter Hole Fix (temp < -0.40): caps moisture <= +0.25 (strictly below H4 = +0.30!) because vanilla
		//      OverworldBiomeBuilder puts UNFROZEN green Biomes.TAIGA at (T0, H4), which punched green holes inside snowy_taiga!
		//   4. Polar Hill Ice-Spikes Guard (temp < -0.40 and Y > 73): keeps moisture >= -0.26 (above H0 = -0.35) so ICE_SPIKES
		//      stays on flat polar plains and never climbs mountains.
		//   5. Boreal/Autumn Field Guard (temp in [-0.45 .. -0.14]): keeps open fields in H1 (>= -0.29, pure PLAINS) so small
		//      orange DAPPLED_FOREST (T1+H0 < -0.35) blobs NEVER pop up in the middle of green fields; instead, DAPPLED_FOREST
		//      forms ONLY as large, cohesive regional autumn woodlands (-10 province noise) in the cool-autumn belt [-0.28 .. -0.15]!
		float veg = synopticVeg - volcanoProx * 0.16f - valleyInfluence * 0.15f;

		// Rule 5: Cohesive Regional Autumn Woodlands vs Clean Open Plains in T1
		float t1ZoneMask = GeoMath.smootherstep(-0.45f, -0.37f, tempRouter)
			* (1.0f - GeoMath.smootherstep(-0.19f, -0.13f, tempRouter));
		float cleanT1PlainsVeg = GeoMath.softMax(veg, -0.28f, 0.03f);
		float autumnLatitudeBelt = GeoMath.smootherstep(-0.29f, -0.24f, tempRouter)
			* (1.0f - GeoMath.smootherstep(-0.18f, -0.14f, tempRouter));
		float regionalAutumnWoodland = GeoMath.smootherstep(0.22f, 0.50f, this.uplandProvinceNoise.get(x * 0.34 + 420.0, z * 0.34 - 310.0));
		float t1CohesiveVeg = GeoMath.lerp(cleanT1PlainsVeg, -0.54f, regionalAutumnWoodland * autumnLatitudeBelt);
		veg = GeoMath.lerp(veg, t1CohesiveVeg, t1ZoneMask);

		// Rule 2: Conifer Taiga Snowline Buffer
		float borealBufferBelt = GeoMath.smootherstep(-0.56f, -0.47f, tempRouter)
			* (1.0f - GeoMath.smootherstep(-0.30f, -0.23f, tempRouter));
		veg = GeoMath.lerp(veg, GeoMath.softMax(veg, 0.18f, 0.04f), borealBufferBelt);

		// Rule 3: Cap T0 Arctic Winter moisture strictly <= +0.245 (< +0.30 H4!) -> ZERO green snowless taiga holes in winter!
		float arcticWinterCapGate = 1.0f - GeoMath.smootherstep(-0.49f, -0.39f, tempRouter);
		veg = GeoMath.lerp(veg, GeoMath.softMin(veg, 0.24f, 0.025f), arcticWinterCapGate);

		// Rule 4: Polar Slope Ice-Spikes Guard
		float polarHillGate = (1.0f - GeoMath.smootherstep(-0.50f, -0.40f, tempRouter))
			* GeoMath.smootherstep(72.0f, 82.0f, finalSurfaceY);
		veg = GeoMath.lerp(veg, GeoMath.softMax(veg, -0.26f, 0.03f), polarHillGate);

		float vegRouter = GeoMath.clampFinite(veg, -1.0f, 1.0f, 0.0f);

		// Guaranteed Real Sandy Beaches (ocean coasts, emerging islands, lake beaches, and meandering river sandbars)
		// Synchronized 1:1 with the terrestrial biome tree-line at wavyBeachEdge (~15-22 blocks from the surf) so golden
		// beach sand meets the wavy meadow/forest edge directly with ZERO bald green grass strip in between!
		float wavyBeachEdge = 0.014f + 0.007f * (0.5f + 0.5f * mesoDetail) + 0.0035f * microDetail;
		float oceanShoreSand = GeoMath.smootherstep(-0.045f, -0.008f, cont)
			* (1.0f - GeoMath.smootherstep(wavyBeachEdge * 0.80f, wavyBeachEdge * 1.18f, cont));
		float emergentIslandSand = (1.0f - GeoMath.smootherstep(-0.03f, 0.01f, cont))
			* GeoMath.smootherstep(58.0f, 60.8f, finalSurfaceY)
			* (1.0f - GeoMath.smootherstep(65.8f, 68.0f, finalSurfaceY));
		float lakeShoreSand = GeoMath.smootherstep(0.03f, 0.20f, lakeMask)
			* GeoMath.smootherstep(58.5f, 60.8f, finalSurfaceY)
			* (1.0f - GeoMath.smootherstep(65.2f, 66.8f, finalSurfaceY));
		float rawSandMask = Math.max(Math.max(oceanShoreSand, emergentIslandSand), Math.max(lakeShoreSand, riverSandbarMask));
		float beachElevationWindow = GeoMath.smootherstep(56.5f, 59.0f, finalSurfaceY)
			* (1.0f - GeoMath.smootherstep(67.2f, 69.5f, finalSurfaceY));
		float cliffAndSwampClear = (1.0f - GeoMath.smootherstep(0.36f, 0.64f, coastalCliffMask))
			* (1.0f - GeoMath.smootherstep(0.28f, 0.58f, swampMask));
		float beachSandMask = GeoMath.clamp01(rawSandMask * beachElevationWindow * cliffAndSwampClear);

		// Marine domain (cont < 0, including emerging oceanic islands/volcanoes): strictly underwater < -0.195 for Y < 61.8
		float marineElevCont = -1.00f
			+ 0.54f * GeoMath.smootherstep(8.0f, 38.0f, finalSurfaceY)
			+ 0.260f * GeoMath.smootherstep(38.0f, 62.0f, finalSurfaceY)
			+ 0.090f * GeoMath.smootherstep(62.0f, 66.0f, finalSurfaceY)
			+ 0.20f * GeoMath.smootherstep(65.8f, 75.5f, finalSurfaceY);
		// Continental domain (cont >= 0): beach biome [-0.19 .. -0.11] ends RIGHT at wavyBeachEdge (~15-22 blocks onshore),
		// immediately entering terrestrial forest/plains biomes along a wavy organic tree line (never dipping back to beach inland!)
		float normalizedBeachT = cont / Math.max(0.008f, wavyBeachEdge);
		float continentalCont = -0.192f
			+ 0.085f * GeoMath.smootherstep(-0.08f, 1.00f, normalizedBeachT)
			+ 0.220f * GeoMath.smootherstep(0.92f, 3.80f, normalizedBeachT)
			+ 0.540f * GeoMath.smootherstep(0.08f, 0.85f, Math.max(0.0f, cont));
		float cliffShoreShift = 0.045f * GeoMath.smootherstep(0.35f, 0.70f, coastalCliffMask)
			* GeoMath.smootherstep(62.0f, 66.0f, finalSurfaceY);
		float shoreDomainBlend = GeoMath.smootherstep(-0.006f, 0.014f, cont);
		float contRouter = GeoMath.clampFinite(
			GeoMath.lerp(marineElevCont, continentalCont, shoreDomainBlend) + cliffShoreShift,
			-1.15f, 1.0f, 0.0f
		);

		// 26.4.1-Aware Geomorphic Erosion Router (zero E1/E2 snow-cherry-orange bullseyes!):
		//   1. Lowlands & rolling hills (Y < 120): E3 (-0.08 +- 0.06) -> cohesive Plains, Forests, Taigas, Dappled Forests,
		//      Savannas, Jungles, and Deserts.
		//   2. Mild-Temperate Pastoral Meadows (temp in [-0.08 .. +0.18], Y = 82..140, regional meadow provinces): gently dip
		//      to E2 (-0.29) -> scenic Meadows & rare Cherry Groves surrounded by green Oak/Birch/Flower Forests (NEVER in cold T1!).
		//   3. Boreal & Temperate Mountains (temp in [-0.42 .. +0.23], Y > 124 -> 175): rise smoothly through E4 (+0.22, upland
		//      forest/taiga) into E5 (+0.50, rocky Windswept Hills / Gravelly Hills / alpine Windswept Spruce Forest) — ZERO snow in summer!
		//   4. Warm & Hot Uplands/Peaks (temp >= +0.23): uplands enter E2 (-0.29, Savanna Plateau / Badlands) and high peaks
		//      enter E0/E1 (-0.78, rocky Stony Peaks / Badlands — zero snow!).
		//   5. True Polar Winter Mountains (temp <= -0.43): rise from E3/E2 snow plains into E0/E1 (-0.82) Snowy Slopes & Frozen/Jagged Peaks!
		float lowlandErosion = -0.08f + rolling * 0.06f;

		float temperateMeadowClimate = GeoMath.smootherstep(-0.10f, -0.02f, tempRouter)
			* (1.0f - GeoMath.smootherstep(0.14f, 0.21f, tempRouter));
		float meadowProvince = GeoMath.smootherstep(0.30f, 0.60f, this.uplandMeadowNoise.get(x * 0.42, z * 0.42))
			* GeoMath.smootherstep(78.0f, 96.0f, finalSurfaceY)
			* (1.0f - GeoMath.smootherstep(134.0f, 154.0f, finalSurfaceY));
		float baseLandErosion = GeoMath.lerp(lowlandErosion, -0.29f, temperateMeadowClimate * meadowProvince);

		float uplandTransition = GeoMath.smootherstep(118.0f, 148.0f, finalSurfaceY);
		float alpinePeakTransition = GeoMath.smootherstep(154.0f, 186.0f, finalSurfaceY);

		float polarZoneWeight = 1.0f - GeoMath.smootherstep(-0.52f, -0.42f, tempRouter);
		float warmZoneWeight = GeoMath.smootherstep(0.23f, 0.34f, tempRouter);

		// Upland target (Y ~ 120..152): +0.18 (E4 forest/taiga) in Boreal/Temperate, -0.29 (E2 plateau) in Polar & Warm/Hot
		float targetUplandErosion = GeoMath.lerp(0.18f, -0.29f, Math.max(polarZoneWeight, warmZoneWeight));
		// Peak target (Y > 154): +0.50 (E5 rocky windswept peaks/alpine forest) in Boreal/Temperate, -0.80 (E0/E1) in Polar & Warm/Hot
		float targetPeakErosion = GeoMath.lerp(0.50f, -0.80f, Math.max(polarZoneWeight, warmZoneWeight));

		float structuredErosion = GeoMath.lerp(baseLandErosion, targetUplandErosion, uplandTransition);
		structuredErosion = GeoMath.lerp(structuredErosion, targetPeakErosion, alpinePeakTransition);
		// Active rocky volcanic cones above Y = 120 use rocky windswept erosion (+0.50) in temperate/boreal, and -0.76 in polar/warm
		float volcanoRockGate = GeoMath.smootherstep(0.35f, 0.68f, volcanoProx) * GeoMath.smootherstep(118.0f, 146.0f, finalSurfaceY);
		structuredErosion = GeoMath.lerp(structuredErosion, GeoMath.lerp(0.50f, -0.76f, Math.max(polarZoneWeight, warmZoneWeight)), volcanoRockGate);
		// Rocky coastal cliffs use E2 (-0.30) right along the coast for stony_shore
		float coastBandOnly = 1.0f - GeoMath.smootherstep(68.0f, 76.0f, finalSurfaceY);
		structuredErosion = GeoMath.lerp(structuredErosion, -0.30f, GeoMath.smootherstep(0.35f, 0.68f, coastalCliffMask) * coastBandOnly);
		// Arid badlands mesas use plateau erosion (-0.30) so badlands/wooded_badlands form naturally on hot dry mesas
		structuredErosion = GeoMath.lerp(structuredErosion, -0.30f, GeoMath.smootherstep(0.25f, 0.65f, aridKarstMask));
		float surfaceErosion = GeoMath.clampFinite(GeoMath.lerp(structuredErosion, 0.74f, swampMask), -1.0f, 1.0f, 0.0f);

		// Watershed-aligned Ridges (Weirdness) Router:
		// Strictly preserves watershed sign on dry land so weirdness crosses 0.0 ONLY inside actual river channels!
		float watershedSign = GeoMath.smoothSign(signedRiver, 1.0e-5f);
		float peakMag = GeoMath.lerp(0.30f + rolling * 0.06f, 0.76f + 0.16f * shapedAlpine, alpinePeakTransition);
		peakMag = GeoMath.lerp(peakMag, 0.26f, swampMask);
		float signedWatershedRidges = watershedSign * Math.clamp(peakMag, 0.18f, 0.94f);
		float surfaceRidges = GeoMath.clampFinite(GeoMath.lerp(signedWatershedRidges, 0.0f, riverChannelMask), -1.0f, 1.0f, 0.25f);

		out.surfaceElevation = finalSurfaceY;
		out.preliminarySurface = Math.clamp(finalSurfaceY - PRELIMINARY_SURFACE_OFFSET, -58.0f, 252.0f);
		// Critical Aquifer Shoreline Fix: keep aquiferSurface at finalSurfaceY - 18.0f (and <= 52.0f whenever finalSurfaceY <= 70.0f)
		// so NoiseBasedAquifer's adjustSurfaceLevel (surf + 8 <= 60 < 63) ALWAYS selects global sea-level water (Y = 63)
		// across all beaches, shorelines, lakes, swamps, and rivers — ZERO rectangular sand walls or dry pits!
		float rawAquiferSurf = finalSurfaceY - AQUIFER_SURFACE_OFFSET;
		if (finalSurfaceY <= 72.0f) {
			float shorePin = GeoMath.smootherstep(72.0f, 65.0f, finalSurfaceY);
			rawAquiferSurf = GeoMath.lerp(rawAquiferSurf, Math.min(rawAquiferSurf, 51.0f), shorePin);
		}
		out.aquiferSurface = Math.clamp(rawAquiferSurf, -60.0f, 240.0f);

		out.continentsRouter = contRouter;
		out.surfaceErosion = surfaceErosion;
		out.surfaceRidges = surfaceRidges;
		out.temperatureRouter = tempRouter;
		out.vegetationRouter = vegRouter;
		out.mountainMask = mountainBarrier;
		out.reliefFactor = Math.max(mountainBarrier, Math.max(volcanoProx * 0.9f, Math.max(coastalCliffMask * 0.8f, Math.max(aridKarstMask, humidKarstMask))));
		out.coastalCliffMask = coastalCliffMask;
		out.rainShadow = rainShadow;
		out.volcanoProximity = volcanoProx;
		out.volcanoCrater = volcanoCrater;
		out.aridKarstMask = aridKarstMask;
		out.humidKarstMask = humidKarstMask;
		out.riverMask = riverChannelMask;
		out.swampMask = swampMask;
		out.beachSandMask = beachSandMask;
	}

	private record VolcanoSample(float targetElevation, float proximity, float craterMask) {
	}

	private VolcanoSample sampleStratovolcano(
		double x,
		double z,
		float localBaseElev,
		float invContScale,
		float frequency,
		float maxElevationCap
	) {
		double cellSize = VolcanoGrid.cellSizeForFrequency(frequency);
		long baseCx = (long) Math.floor(x / cellSize);
		long baseCz = (long) Math.floor(z / cellSize);
		float spawnChance = VolcanoGrid.spawnChanceForFrequency(frequency);

		float bestTargetY = -1000.0f;
		float bestProx = 0.0f;
		float bestCrater = 0.0f;

		for (int dx = -1; dx <= 1; dx++) {
			int cx = (int) (baseCx + dx);
			for (int dz = -1; dz <= 1; dz++) {
				int cz = (int) (baseCz + dz);
				long h = GeoMath.cellHash(this.volcanoSeed, cx, cz);
				if (GeoMath.hashFloat01(h, 1) > spawnChance) {
					continue;
				}

				double vx = ((double) (baseCx + dx) + VolcanoGrid.JITTER_MARGIN + VolcanoGrid.JITTER_SPAN * GeoMath.hashFloat01(h, 2)) * cellSize;
				double vz = ((double) (baseCz + dz) + VolcanoGrid.JITTER_MARGIN + VolcanoGrid.JITTER_SPAN * GeoMath.hashFloat01(h, 3)) * cellSize;

				double ddx = x - vx;
				double ddz = z - vz;
				float coneRadius = VolcanoGrid.MIN_CONE_RADIUS + VolcanoGrid.CONE_RADIUS_VARIATION * GeoMath.hashFloat01(h, 4);
				float influenceRadius = coneRadius * VolcanoGrid.INFLUENCE_RADIUS_MULTIPLIER;
				double distSq = ddx * ddx + ddz * ddz;
				if (distSq >= (double) influenceRadius * (double) influenceRadius) {
					continue;
				}

				float centerPlateCont = sampleMacroPlateField(vx, vz, invContScale);
				boolean isOceanicVolcano = centerPlateCont <= VolcanoGrid.OCEANIC_VOLCANO_MAX_CONT;
				boolean isContinentalVolcano = centerPlateCont >= VolcanoGrid.CONTINENTAL_VOLCANO_MIN_CONT;
				if (!isOceanicVolcano && !isContinentalVolcano) {
					continue;
				}

				float dist = (float) Math.sqrt(distSq);
				float radialGully = this.volcanoRadialNoise.get(x * 0.75, z * 0.75) * 0.065f;
				float warpedDist = Math.max(0.0f, dist * (1.0f + radialGully));

				float prox = 1.0f - GeoMath.smootherstep(0.0f, influenceRadius, warpedDist);
				if (prox <= 0.0f) {
					continue;
				}

				float rawSummitY = (isOceanicVolcano ? 158.0f : 178.0f) + 38.0f * GeoMath.hashFloat01(h, 5);
				float summitY = Math.min(rawSummitY, maxElevationCap - 6.0f);
				float apronBaseY = isOceanicVolcano
					? GeoMath.lerp(localBaseElev, 58.0f, GeoMath.smootherstep(influenceRadius, coneRadius * 0.82f, warpedDist))
					: Math.max(72.0f, localBaseElev);

				float coneT = GeoMath.clamp01(1.0f - warpedDist / coneRadius);
				float flankCurve = (float) Math.pow(coneT, 1.48) * (0.82f + 0.18f * GeoMath.smoothstep(0.0f, 0.85f, coneT));
				float elev = apronBaseY + Math.max(0.0f, summitY - apronBaseY) * flankCurve;

				float craterRadius = 24.0f + 12.0f * GeoMath.hashFloat01(h, 6);
				float craterMask = 0.0f;
				if (warpedDist < craterRadius * 1.28f) {
					craterMask = 1.0f - GeoMath.smootherstep(craterRadius * 0.35f, craterRadius * 1.15f, warpedDist);
					float craterDepth = 18.0f + 12.0f * GeoMath.hashFloat01(h, 7);
					elev -= craterDepth * (1.0f - GeoMath.smootherstep(0.0f, craterRadius * 1.08f, warpedDist));
				}

				if (prox > bestProx) {
					bestProx = prox;
					bestTargetY = elev;
					bestCrater = craterMask;
				}
			}
		}

		return new VolcanoSample(bestTargetY, bestProx, bestCrater);
	}

	/**
	 * 3D erosion router: deep underground beneath stratovolcanoes blends into {@code [0.55..0.90]}
	 * so Minecraft 26.4.1 places {@code minecraft:sulfur_caves} under volcanic zones.
	 */
	public float sampleErosion3D(TectonicColumn col, int blockY) {
		if (col.volcanoProximity > 0.16f) {
			float depthBelowSurface = col.surfaceElevation - blockY;
			if (depthBelowSurface > 14.0f) {
				float ugBlend = GeoMath.smootherstep(14.0f, 34.0f, depthBelowSurface)
					* GeoMath.smootherstep(0.16f, 0.42f, col.volcanoProximity);
				return GeoMath.lerp(col.surfaceErosion, 0.74f, ugBlend);
			}
		}
		return col.surfaceErosion;
	}

	/**
	 * 3D ridges (weirdness) router: deep underground beneath stratovolcanoes blends to {@code -0.97}
	 * to match Minecraft 26.4.1's {@code Biomes.SULFUR_CAVES} multi-noise interval {@code [-1.1, -0.85]}.
	 */
	public float sampleRidges3D(TectonicColumn col, int blockY) {
		if (col.volcanoProximity > 0.16f) {
			float depthBelowSurface = col.surfaceElevation - blockY;
			if (depthBelowSurface > 14.0f) {
				float ugBlend = GeoMath.smootherstep(14.0f, 34.0f, depthBelowSurface)
					* GeoMath.smootherstep(0.16f, 0.42f, col.volcanoProximity);
				return GeoMath.lerp(col.surfaceRidges, -0.97f, ugBlend);
			}
		}
		return col.surfaceRidges;
	}

	/**
	 * 3D depth router: {@code 0.0} at surface, {@code 0.2..0.9} in cave-biome strata, {@code >1.0} in deep dark strata.
	 */
	public float sampleDepth3D(TectonicColumn col, int blockY) {
		float distBelowSurface = col.surfaceElevation - blockY;
		if (distBelowSurface <= 0.0f) {
			return Math.clamp(distBelowSurface / 128.0f, -1.5f, 0.0f);
		}
		float surfaceBased = distBelowSurface / 96.0f;
		float deepDarkBoost = GeoMath.smootherstep(-4.0f, -38.0f, (float) blockY) * 0.55f;
		if (col.volcanoProximity > 0.22f && blockY > -18) {
			return Math.min(0.86f, surfaceBased);
		}
		float minCaveDepth = 0.22f * GeoMath.smoothstep(4.0f, 18.0f, distBelowSurface);
		return Math.clamp(Math.max(surfaceBased * 0.78f, minCaveDepth) + deepDarkBoost, 0.0f, 1.5f);
	}

	/**
	 * Smooth, Beardifier-calibrated 3D terrain density.
	 * Keeps the shoreline band ({@code Y < 65.5}) completely free of 3D noise overhangs so coastlines and water edges
	 * are clean and natural, while adding organic 3D hillside texture above {@code Y = 66} and crags on mountain cliffs.
	 */
	public float sampleTerrain3D(TectonicColumn col, int blockX, int blockY, int blockZ) {
		// Strictly zero 3D noise at and below shoreline (Y <= 65.2) so beaches never get weird overhanging blocks or holes!
		float aboveShoreGate = GeoMath.smootherstep(65.2f, 69.5f, col.surfaceElevation);
		if (aboveShoreGate <= 0.001f) {
			float cleanDensity = (col.surfaceElevation - (float) blockY) * TERRAIN_VERTICAL_DENSITY_SCALE;
			return GeoMath.clampFinite(cleanDensity, -4.0f, 4.0f, 0.0f);
		}

		float cliffIntensity = Math.max(col.reliefFactor, Math.max(col.coastalCliffMask, col.humidKarstMask));
		float hillside3D = this.hillside3DNoise.get(blockX * 0.55, blockY * 0.70, blockZ * 0.55) * 0.85f;
		float cragAmp = 2.50f * GeoMath.smootherstep(0.18f, 0.80f, cliffIntensity);
		float crag3D = this.cliff3DNoise.get(blockX * 0.65, blockY * 0.85, blockZ * 0.65) * cragAmp;

		float valleyDamp = 1.0f - 0.85f * Math.max(col.swampMask, col.riverMask);
		float total3D = (hillside3D + crag3D) * aboveShoreGate * valleyDamp;

		float rawDensity = (col.surfaceElevation + total3D - (float) blockY) * TERRAIN_VERTICAL_DENSITY_SCALE;
		return GeoMath.clampFinite(rawDensity, -4.0f, 4.0f, 0.0f);
	}

	/**
	 * Strong cave roof seal: seals the top 40 blocks beneath all oceans, beaches, rivers, lakes, and plains,
	 * permitting only rare major cave entrances high on rugged mountain/karst flanks.
	 */
	public float sampleCaveRoofSeal3D(TectonicColumn col, int blockX, int blockY, int blockZ) {
		float depthBelow = col.surfaceElevation - blockY;
		if (depthBelow > 42.0f) {
			return 0.0f;
		}
		float verticalSeal = 1.0f - GeoMath.smootherstep(14.0f, 42.0f, depthBelow);

		float ruggedEntranceEligibility = GeoMath.smootherstep(76.0f, 92.0f, col.surfaceElevation)
			* GeoMath.smootherstep(0.32f, 0.55f, col.reliefFactor)
			* (1.0f - col.riverMask)
			* (1.0f - col.swampMask);

		if (ruggedEntranceEligibility <= 0.001f) {
			return verticalSeal * 1.75f;
		}

		float mouthNoise = this.caveMouthGateNoise.get(blockX * 0.60, blockY * 0.30, blockZ * 0.60);
		float mouthOpen = GeoMath.smootherstep(0.64f, 0.78f, mouthNoise) * ruggedEntranceEligibility;
		return verticalSeal * (1.0f - mouthOpen) * 1.75f;
	}
}
