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
	private static final double SHORELINE_COVE_WARP_BLOCKS = 34.0;
	private static final double MOUNTAIN_WARP_BLOCKS = 85.0;
	private static final double RIVER_WARP_MACRO_BLOCKS = 150.0;
	private static final double RIVER_WARP_MEANDER_BLOCKS = 28.0;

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

	// Multi-octave hills, dunes, gullies, and micro-relief (active right down to beaches so zero parallel steps!)
	private final Noise rollingHillsNoise;
	private final Noise mesoscaleDetailNoise;
	private final Noise erosionGullyNoise;
	private final Noise microSurfaceNoise;

	// Fold-belt mountains, broad foothills, rocky ridgelines, spurs, and flank gullies
	private final Noise mountainBeltNoise;
	private final Noise mountainProminenceNoise;
	private final Noise mountainRidgePrimary;
	private final Noise mountainRidgeSecondary;
	private final Noise mountainSpurNoise;
	private final Noise mountainErosionNoise;
	private final Noise foothillsNoise;

	// Stratovolcano radial gullies
	private final Noise volcanoRadialNoise;

	// Real-world macro synoptic climate belts (ultra-clean regional zones without small blotchy confetti!)
	private final Noise windAngleNoise;
	private final Noise temperatureSynopticNoise;
	private final Noise temperatureRegionalNoise;
	private final Noise humiditySynopticNoise;
	private final Noise humidityRegionalNoise;
	private final Noise biomeEdgeDitherNoise;

	// Karst provinces
	private final Noise karstProvinceNoise;
	private final Noise mesaCaprockNoise;
	private final Noise coastalKarstHillNoise;

	// Hydrology (continuous rivers, glacial U-troughs, lakes with islands, lowland swamps)
	private final Noise riverWarpXNoise;
	private final Noise riverWarpZNoise;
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

		this.macroContinentNoise = createNoise(ctx, "continent_macro", -11, 1.4, 1.05, 0.7, 0.4);
		this.regionalContinentNoise = createNoise(ctx, "continent_regional", -9, 1.0, 0.65, 0.35);
		this.islandSwellNoise = createNoise(ctx, "island_swell", -9, 1.0, 0.45);
		this.coastalCliffNoise = createNoise(ctx, "coastal_cliffs", -9, 1.0, 0.55, 0.25);

		this.rollingHillsNoise = createNoise(ctx, "rolling_hills", -8, 1.0, 0.65, 0.38, 0.20);
		this.mesoscaleDetailNoise = createNoise(ctx, "mesoscale_detail", -6, 1.0, 0.62, 0.34, 0.18);
		this.erosionGullyNoise = createNoise(ctx, "erosion_gully", -6, 1.0, 0.55, 0.28);
		this.microSurfaceNoise = createNoise(ctx, "micro_surface", -4, 1.0, 0.48);

		this.mountainBeltNoise = createNoise(ctx, "mountain_belt", -10, 1.25, 0.80, 0.42);
		this.mountainProminenceNoise = createNoise(ctx, "mountain_prominence", -11, 1.0, 0.5);
		this.mountainRidgePrimary = createNoise(ctx, "mountain_ridge_a", -8, 1.0, 0.55, 0.28);
		this.mountainRidgeSecondary = createNoise(ctx, "mountain_ridge_b", -7, 1.0, 0.52, 0.26);
		this.mountainSpurNoise = createNoise(ctx, "mountain_spur", -6, 1.0, 0.50, 0.24);
		this.mountainErosionNoise = createNoise(ctx, "mountain_erosion", -5, 1.0, 0.48);
		this.foothillsNoise = createNoise(ctx, "foothills", -7, 1.0, 0.60, 0.32, 0.16);

		this.volcanoRadialNoise = createNoise(ctx, "volcano_radial", -6, 1.0, 0.55, 0.25);

		// Large, Earth-like climatic belts (-12 = 4096 blocks fundamental, sampled at 0.34 -> ~6,000-8,000 block belts!)
		// Zero noisy mid-octaves so temperature/humidity transition smoothly across broad geographic zones without blotches!
		this.windAngleNoise = createNoise(ctx, "wind_angle", -12, 1.0, 0.45);
		this.temperatureSynopticNoise = createNoise(ctx, "temperature_synoptic", -12, 1.4, 0.55);
		this.temperatureRegionalNoise = createNoise(ctx, "temperature_regional", -10, 1.0, 0.35);
		this.humiditySynopticNoise = createNoise(ctx, "humidity_synoptic", -12, 1.35, 0.60);
		this.humidityRegionalNoise = createNoise(ctx, "humidity_regional", -10, 1.0, 0.40);
		// Tiny organic tree-line dither (+-0.014) so biome edges have natural irregular tree borders without creating mini-biomes
		this.biomeEdgeDitherNoise = createNoise(ctx, "biome_edge_dither", -5, 1.0, 0.45);

		this.karstProvinceNoise = createNoise(ctx, "karst_province", -10, 1.2, 0.65);
		this.mesaCaprockNoise = createNoise(ctx, "karst_mesa", -7, 1.0, 0.48);
		this.coastalKarstHillNoise = createNoise(ctx, "karst_coastal_hills", -7, 1.0, 0.45);

		this.riverWarpXNoise = createNoise(ctx, "river_warp_x", -10, 1.0, 0.55, 0.25);
		this.riverWarpZNoise = createNoise(ctx, "river_warp_z", -10, 1.0, 0.55, 0.25);
		this.riverNetworkNoise = createNoise(ctx, "river_network", -10, 1.25, 0.32);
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
		double wx = sx + this.warpXNoise.get(sx * 0.55, sz * 0.55) * PLATE_WARP_BLOCKS
			+ this.shorelineCoveNoise.get(sx * 0.75, sz * 0.75) * SHORELINE_COVE_WARP_BLOCKS;
		double wz = sz + this.warpZNoise.get(sx * 0.55, sz * 0.55) * PLATE_WARP_BLOCKS
			+ this.shorelineCoveNoise.get(sx * 0.75 + 310.0, sz * 0.75 - 240.0) * SHORELINE_COVE_WARP_BLOCKS;

		float macro = this.macroContinentNoise.get(wx * 0.52, wz * 0.52);
		float regional = this.regionalContinentNoise.get(wx * 0.65, wz * 0.65);
		return GeoMath.clampFinite(macro * 0.80f + regional * 0.30f + 0.06f, -1.15f, 1.0f, 0.0f);
	}

	private float sampleContinentField(double blockX, double blockZ, float invContScale) {
		float plateCont = sampleMacroPlateField(blockX, blockZ, invContScale);
		if (plateCont < -0.22f) {
			double sx = blockX * invContScale;
			double sz = blockZ * invContScale;
			float swell = this.islandSwellNoise.get(sx * 0.65, sz * 0.65);
			float islandShield = GeoMath.smootherstep(0.36f, 0.88f, swell);
			float deepOceanFactor = GeoMath.smootherstep(-0.22f, -0.60f, plateCont);
			plateCont += islandShield * deepOceanFactor * 0.62f;
		}
		return GeoMath.clampFinite(plateCont, -1.15f, 1.0f, 0.0f);
	}

	private float sampleMountainBarrier(double blockX, double blockZ, float cont) {
		if (cont < -0.10f) {
			return 0.0f;
		}
		double wx = blockX + this.warpXNoise.get(blockX * 0.65, blockZ * 0.65) * MOUNTAIN_WARP_BLOCKS;
		double wz = blockZ + this.warpZNoise.get(blockX * 0.65, blockZ * 0.65) * MOUNTAIN_WARP_BLOCKS;

		float beltRaw = this.mountainBeltNoise.get(wx * 0.56, wz * 0.56);
		float foldBelt = GeoMath.roundedRidge(beltRaw, 1.18f);
		float beltMask = GeoMath.smootherstep(0.34f, 0.86f, foldBelt);
		float inlandGate = GeoMath.smootherstep(-0.08f, 0.22f, cont);
		return beltMask * inlandGate;
	}

	/**
	 * Calibrates raw synoptic multi-octave Perlin climate noise (whose empirical standard deviation is ~0.24)
	 * onto [-0.98, +0.98] so all 5 Earth-like climate zones appear in realistic geographic proportions:
	 * ~10-14% Polar Winter (T0), ~20-24% Boreal/Taiga (T1), ~32-38% Temperate Plains/Forests (T2),
	 * ~20-24% Warm Savanna/Jungle (T3), and ~8-13% Hot Arid Desert/Badlands (T4).
	 */
	private static float calibrateRealWorldTemperature(float rawTemp) {
		float t = GeoMath.clampFinite(rawTemp, -1.5f, 1.5f, 0.0f) * 1.62f - 0.09f;
		float eased = t - 0.08f * (float) Math.sin(Math.clamp(t - 0.025f, -0.45f, 0.45f) * (Math.PI / 0.90));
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

		// Positive-only 2D dune & coastal hillock undulation [0 .. +1] active IMMEDIATELY onshore (cont > 0.01)
		// so coastal deserts, plains, and beaches NEVER form ruler-straight parallel 1-block contour steps,
		// while being >= 0 guarantees dry land NEVER dips back below sea level 63!
		float positiveCoastalDunes = (0.5f + 0.5f * rolling) * 3.8f
			+ (0.5f + 0.5f * mesoDetail) * 2.4f
			+ gullyCrest * 2.0f
			+ (0.5f + 0.5f * microDetail) * 0.9f;

		// Continuous bathymetry & continental base curve anchored strictly at Y = 63.0 when cont == 0.0:
		float abyssalToShelf = GeoMath.smootherstep(-1.05f, -0.44f, cont) * 34.0f;    // -11 -> +23
		float shelfToNearshore = GeoMath.smootherstep(-0.46f, -0.06f, cont) * 33.0f;  // +23 -> +56
		float nearshoreToBeach = GeoMath.smootherstep(-0.08f, 0.025f, cont) * 8.8f;   // +56 -> +64.8 (crosses 63.0 right at cont ~ 0.0)
		float coastalPlainRise = GeoMath.smootherstep(0.01f, 0.22f, cont) * 6.5f;     // +64.8 -> +71.3
		float deepInteriorRise = GeoMath.smootherstep(0.16f, 0.88f, cont) * 14.0f;    // +71.3 -> +85.3
		float smoothBase = -11.0f + abyssalToShelf + shelfToNearshore + nearshoreToBeach + coastalPlainRise + deepInteriorRise;

		// Coastal rocky headlands (rise onshore from the waterline and blend smoothly inland over 350+ blocks)
		float cliffRaw = this.coastalCliffNoise.get(x * 0.62, z * 0.62);
		float mountainBarrier = sampleMountainBarrier(x, z, cont);
		float headlandCoastEnvelope = GeoMath.smootherstep(-0.005f, 0.055f, cont)
			* (1.0f - GeoMath.smootherstep(0.14f, 0.48f, cont));
		float cliffStrength = GeoMath.smootherstep(0.26f, 0.64f, cliffRaw + mountainBarrier * 0.42f);
		float coastalCliffMask = cliffStrength * headlandCoastEnvelope;
		float headlandAdd = coastalCliffMask * (15.0f + Math.max(0.0f, cliffRaw) * 14.0f + mesoDetail * 2.4f);

		// Underwater bathymetric undulation fades out approaching cont = -0.03 so shallow water stays < 61.5
		float underwaterDetailMask = 1.0f - GeoMath.smootherstep(-0.16f, -0.03f, cont);
		float oceanFloorRelief = rolling * 2.6f * underwaterDetailMask;

		// Onshore 2D relief starts right at the upper beach (cont = 0.008) using positive-biased coastal dunes/hillocks,
		// expanding inland into full multi-octave rolling terrain — breaking up all parallel contour lines!
		float onshoreGate = GeoMath.smootherstep(0.005f, 0.065f, cont);
		float inlandDepthGate = GeoMath.smootherstep(0.08f, 0.42f, cont);
		float inlandExtraRelief = inlandDepthGate * (
			rolling * 4.8f + mesoDetail * 2.4f + (gullyCrest - 0.45f) * 3.6f + microDetail * 0.7f
		);
		float rawLandElev = smoothBase + headlandAdd + onshoreGate * positiveCoastalDunes + inlandExtraRelief;

		// Enforce strict dry-land floor >= MIN_DRY_LAND_ELEVATION (64.6) wherever cont > 0.03 (before rivers/lakes/swamps)
		float strictDryLandGate = GeoMath.smootherstep(0.015f, 0.055f, cont);
		float dryLandProtected = GeoMath.softMax(rawLandElev, MIN_DRY_LAND_ELEVATION, 1.2f);
		float baseElev = GeoMath.lerp(rawLandElev + oceanFloorRelief, dryLandProtected, strictDryLandGate);

		// 2. Expressive Multi-Octave Mountain Ranges & Broad Foothills (Y ~ 160-220, max <= 232)
		double mwx = x + this.warpXNoise.get(x * 0.75, z * 0.75) * MOUNTAIN_WARP_BLOCKS;
		double mwz = z + this.warpZNoise.get(x * 0.75, z * 0.75) * MOUNTAIN_WARP_BLOCKS;

		float foothillGate = GeoMath.smootherstep(0.01f, 0.46f, mountainBarrier) * GeoMath.smootherstep(0.01f, 0.16f, cont);
		float foothillWave = 0.5f + 0.5f * this.foothillsNoise.get(mwx * 0.72, mwz * 0.72);
		float foothillErosion = (0.65f + 0.35f * gullyCrest) * foothillWave;
		float foothillAdd = foothillGate * (8.0f + 22.0f * foothillErosion + mesoDetail * 3.0f) * cfg.mountainHeightScale;

		float r1 = GeoMath.craggyRidge(this.mountainRidgePrimary.get(mwx * 0.64, mwz * 0.64), 1.24f);
		float r2 = GeoMath.craggyRidge(this.mountainRidgeSecondary.get(mwx * 1.12 + 240.0, mwz * 1.12 - 170.0), 1.28f);
		float spurs = GeoMath.craggyRidge(this.mountainSpurNoise.get(x * 0.88, z * 0.88), 1.32f);
		float flankGully = GeoMath.craggyRidge(this.mountainErosionNoise.get(x * 0.82, z * 0.82), 1.35f);

		float rawAlpine = r1 * 0.56f + (r1 * r2) * 0.25f + (r1 * spurs) * 0.14f + (r1 * flankGully) * 0.09f;
		float midSlopeMask = rawAlpine * (1.0f - rawAlpine) * 4.0f;
		float erodedAlpine = Math.max(0.0f, rawAlpine - midSlopeMask * (1.0f - flankGully) * 0.14f);
		float shapedAlpine = erodedAlpine / (1.0f + 0.22f * erodedAlpine);

		float prominenceRaw = this.mountainProminenceNoise.get(x * 0.55, z * 0.55);
		float superPeakBonus = GeoMath.smootherstep(0.36f, 0.82f, prominenceRaw) * 24.0f;

		float alpineEnvelope = GeoMath.smootherstep(0.14f, 0.86f, mountainBarrier);
		float alpineAmplitude = (104.0f + superPeakBonus) * cfg.mountainHeightScale;
		float mountainAdd = foothillAdd + alpineEnvelope * (shapedAlpine * alpineAmplitude + mesoDetail * 3.2f + microDetail * 1.1f);

		float elevWithMountains = GeoMath.softMin(baseElev + mountainAdd, cfg.maxMountainElevation, 12.0f);

		// 3. Orographic Rain Shadow
		float rainShadow = 0.0f;
		if (cfg.enableRainShadow && cont > -0.15f) {
			float windAngle = this.windAngleNoise.get(x * 0.40, z * 0.40) * (float) Math.PI;
			double ux = Math.cos(windAngle);
			double uz = Math.sin(windAngle);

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

		// 4. Real-World Synoptic Macro Climate Belts (~6,000-8,000 block smooth zones, zero small patchy confetti!)
		double cwx = (x + this.warpXNoise.get(x * 0.45, z * 0.45) * 90.0) * invClimScale;
		double cwz = (z + this.warpZNoise.get(x * 0.45, z * 0.45) * 90.0) * invClimScale;

		float dither = this.biomeEdgeDitherNoise.get(x * 0.65, z * 0.65) * 0.010f;
		float synopticTemp = this.temperatureSynopticNoise.get(cwx * 0.34, cwz * 0.34) * 0.88f
			+ this.temperatureRegionalNoise.get(cwx * 0.42, cwz * 0.42) * 0.16f;
		float baseClimateTemp = calibrateRealWorldTemperature(synopticTemp) + dither;

		float rawHumidity = this.humiditySynopticNoise.get(cwx * 0.36, cwz * 0.36) * 0.86f
			+ this.humidityRegionalNoise.get(cwx * 0.44, cwz * 0.44) * 0.18f
			+ rainShadow * 0.65f;
		float synopticVeg = calibrateRealWorldHumidity(rawHumidity) + dither;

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

		// 7. Continuous Rivers & Sweeping Glacial U-Valleys (cleanly carved below Y = 58.5 so rivers never dry out!)
		float riverScaleInv = 1.0f / cfg.riverScale;
		double rwx = x * riverScaleInv
			+ this.riverWarpXNoise.get(x * 0.65, z * 0.65) * RIVER_WARP_MACRO_BLOCKS
			+ this.warpXNoise.get(x * 1.6, z * 1.6) * RIVER_WARP_MEANDER_BLOCKS;
		double rwz = z * riverScaleInv
			+ this.riverWarpZNoise.get(x * 0.65, z * 0.65) * RIVER_WARP_MACRO_BLOCKS
			+ this.warpZNoise.get(x * 1.6, z * 1.6) * RIVER_WARP_MEANDER_BLOCKS;

		float signedRiver = this.riverNetworkNoise.get(rwx * 0.52, rwz * 0.52);
		float riverSignal = Math.abs(signedRiver);
		float riverLandGate = GeoMath.smootherstep(-0.06f, 0.04f, cont)
			* (1.0f - GeoMath.smootherstep(0.08f, 0.35f, volcanoProx));

		float postHydroElev = preHydroElev;
		float riverChannelMask = 0.0f;
		float valleyInfluence = 0.0f;

		if (riverLandGate > 0.001f) {
			float mountainRelief = GeoMath.clamp01((preHydroElev - 70.0f) / 95.0f);
			float valleyThreshold = 0.052f + 0.082f * mountainRelief;
			if (riverSignal < valleyThreshold) {
				float vt = riverSignal / valleyThreshold;
				float uProfile = GeoMath.smootherstep(0.0f, 1.0f, vt);
				valleyInfluence = (1.0f - uProfile) * riverLandGate;
				// Keep valley banks safely above MIN_DRY_LAND_ELEVATION (65.0..67.5) until the actual water channel!
				float valleyFloorTarget = 65.0f + mountainRelief * 2.5f + (0.5f + 0.5f * microDetail) * 0.6f;
				if (postHydroElev > valleyFloorTarget) {
					postHydroElev = GeoMath.lerp(postHydroElev, valleyFloorTarget, valleyInfluence);
				}
			}

			float channelThreshold = 0.0145f + 0.0035f * (1.0f - mountainRelief);
			if (riverSignal < channelThreshold) {
				float ct = riverSignal / channelThreshold;
				float bedProfile = 1.0f - GeoMath.smootherstep(0.0f, 1.0f, ct);
				float riverBedY = 56.5f + 1.2f * mountainRelief;
				postHydroElev = GeoMath.lerp(postHydroElev, GeoMath.softMin(postHydroElev, riverBedY, 2.0f), bedProfile * riverLandGate);
				float inlandBiomeGate = GeoMath.smootherstep(0.01f, 0.08f, cont);
				riverChannelMask = bedProfile * inlandBiomeGate * (1.0f - GeoMath.smootherstep(0.15f, 0.40f, volcanoProx));
			}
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

		// 10. Real-World Geomorphic Biome Transition System (eliminates snow-next-to-savanna & green-rivers-in-snow!)
		//   - DO NOT subtract elevation cooling from warm/mild-temperate regions: warm mountains stay warm so
		//     OverworldBiomeBuilder naturally places rocky STONY_PEAKS / SAVANNA_PLATEAU / BADLANDS / MEADOW instead of white snow!
		//   - In already cold/polar zones (baseClimateTemp < -0.45), BOTH valleys and mountains stay < -0.45 so rivers in
		//     snowy regions are ALWAYS frozen_river with snowy banks (never green forest strips inside snow!).
		//   - Only genuinely cool/cold high alpine summits (Y > 168 and baseClimateTemp < -0.06) cool toward alpine snow caps.
		float alpineColdEligibility = 1.0f - GeoMath.smootherstep(-0.18f, -0.04f, baseClimateTemp);
		float highSummitCooling = GeoMath.smootherstep(166.0f, 212.0f, finalSurfaceY) * alpineColdEligibility * 0.16f;

		float tempRouter = GeoMath.clampFinite(baseClimateTemp - highSummitCooling, -1.0f, 1.0f, 0.0f);
		float vegRouter = GeoMath.clampFinite(synopticVeg - volcanoProx * 0.25f, -1.0f, 1.0f, 0.0f);

		// Strict Sea-Level-Coupled Continentalness Router:
		//   - Underwater Y < 38.0            -> [-1.00 .. -0.46] (deep_*_ocean, strictly deep underwater)
		//   - Underwater Y in [38.0 .. 62.0] -> [-0.46 .. -0.195] (*_ocean, NEVER spawns above Y = 62.0!)
		//   - Shoreline  Y in [62.0 .. 67.4] -> [-0.195 .. -0.11] (beach / snowy_beach / stony_shore right at sea level 63)
		//   - Dry Land   Y > 67.4            -> [-0.10 .. +0.85] (terrestrial biomes, including oceanic islands & volcanoes!)
		//   - Inland basins (cont > 0.04, i.e. inland rivers, lakes, swamps) are protected >= +0.12 so they never become oceans.
		float elevCont = -1.00f
			+ 0.54f * GeoMath.smootherstep(8.0f, 38.0f, finalSurfaceY)
			+ 0.265f * GeoMath.smootherstep(38.0f, 62.0f, finalSurfaceY)
			+ 0.085f * GeoMath.smootherstep(62.0f, 67.4f, finalSurfaceY)
			+ 0.21f * GeoMath.smootherstep(66.8f, 78.8f, finalSurfaceY)
			+ 0.55f * GeoMath.smootherstep(0.08f, 0.85f, Math.max(0.0f, cont));
		float cliffShoreShift = 0.07f * GeoMath.smootherstep(0.32f, 0.68f, coastalCliffMask)
			* GeoMath.smootherstep(62.0f, 66.0f, finalSurfaceY);
		float coastalCont = elevCont + cliffShoreShift;
		float inlandProtectedCont = GeoMath.softMax(coastalCont, 0.12f, 0.04f);
		float contRouter = GeoMath.clampFinite(
			GeoMath.lerp(coastalCont, inlandProtectedCont, GeoMath.smootherstep(0.04f, 0.10f, cont)),
			-1.15f, 1.0f, 0.0f
		);

		// Structured Erosion Router with Climate Buffer Guard:
		//   - Lowland plains & rolling hills (Y < 118): held cleanly inside E3 [-0.15 .. -0.01] -> cohesive Plains, Forests,
		//     Taigas, Savannas, and Deserts with ZERO shattered/windswept/snowy_slopes corner-clipping!
		//   - Upland foothills, coastal cliffs & plateaus (Y = 118 .. 164): smoothly enter E2 [-0.33 .. -0.25] -> Meadows,
		//     Savanna Plateaus, Wooded Badlands, Cherry Groves, Stony Shores (still >= -0.35 so warm/temperate hills NEVER freeze!).
		//   - High Alpine Peaks (Y > 164): enter E1/E0 (-0.84) ONLY in cold/cool-temperate zones (tempRouter <= -0.08,
		//     giving snow-capped Jagged/Frozen Peaks far away from T3 Savannas) OR genuinely warm zones (tempRouter >= +0.26,
		//     giving rocky Stony Peaks / Badlands). Across the [-0.08 .. +0.26] buffer belt, mountains stay in E2 (-0.31)
		//     upland Meadows/Forests so snow NEVER touches savanna/desert/jungle!
		float lowlandErosion = -0.08f + rolling * 0.07f; // Strictly inside E3 [-0.2225, +0.05]
		float uplandTransition = GeoMath.smootherstep(118.0f, 146.0f, finalSurfaceY);
		float alpinePeakTransition = GeoMath.smootherstep(162.0f, 192.0f, finalSurfaceY);

		float coldAlpineGate = 1.0f - GeoMath.smootherstep(-0.16f, -0.08f, tempRouter);
		float warmRockyAlpineGate = GeoMath.smootherstep(0.24f, 0.32f, tempRouter);
		float alpineE0E1Eligibility = Math.max(coldAlpineGate, warmRockyAlpineGate);
		float targetPeakErosion = GeoMath.lerp(-0.31f, -0.84f, alpineE0E1Eligibility);

		float structuredErosion = GeoMath.lerp(lowlandErosion, -0.29f, uplandTransition);
		structuredErosion = GeoMath.lerp(structuredErosion, targetPeakErosion, alpinePeakTransition);
		// Rocky coastal cliffs use E2 (-0.30) which triggers stony_shore along the coast without causing E1 snow inland!
		structuredErosion = GeoMath.lerp(structuredErosion, -0.30f, GeoMath.smootherstep(0.32f, 0.65f, coastalCliffMask));
		// Arid badlands mesas use plateau erosion (-0.30) so badlands/wooded_badlands form naturally on hot dry mesas
		structuredErosion = GeoMath.lerp(structuredErosion, -0.30f, GeoMath.smootherstep(0.25f, 0.65f, aridKarstMask));
		float surfaceErosion = GeoMath.clampFinite(GeoMath.lerp(structuredErosion, 0.74f, swampMask), -1.0f, 1.0f, 0.0f);

		// Watershed-aligned Ridges (Weirdness) Router:
		// Smoothly constant sign within each river watershed (+-0.32 on plains, +-0.76 on peaks), crossing 0.0 ONLY inside rivers!
		float watershedSign = GeoMath.smoothSign(signedRiver, 1.0e-5f);
		float peakMag = GeoMath.lerp(0.30f + rolling * 0.06f, 0.76f + 0.16f * shapedAlpine, alpinePeakTransition);
		peakMag = GeoMath.lerp(peakMag, 0.26f, swampMask);
		float signedWatershedRidges = watershedSign * Math.clamp(peakMag, 0.18f, 0.94f);
		float cliffAdjustedRidges = GeoMath.lerp(signedWatershedRidges, -0.14f, GeoMath.smootherstep(0.35f, 0.68f, coastalCliffMask));
		float surfaceRidges = GeoMath.clampFinite(GeoMath.lerp(cliffAdjustedRidges, 0.0f, riverChannelMask), -1.0f, 1.0f, 0.25f);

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
