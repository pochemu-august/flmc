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
 * Thread-safe, strictly continuous multi-scale tectonic, erosional, and hydrological Overworld terrain model
 * for Minecraft 26.4.1.
 * <p>
 * Combines macro-scale tectonic plates, fold-belt mountains, stratovolcanoes, rain shadow, and drainage networks
 * with mesoscale and microscale multi-octave erosion detail — using zero piecewise step branches so hillsides
 * never exhibit sudden vertical cuts, flat contour saucers, or arbitrary biome phase shifts.
 */
public final class TectonicWorldModel {
	public static final float SEA_LEVEL = 63.0f;

	private static final float MIN_WORLD_SURFACE_Y = -36.0f;
	private static final float MAX_WORLD_SURFACE_Y = 256.0f;
	private static final float PRELIMINARY_SURFACE_OFFSET = 4.0f;
	private static final float TERRAIN_VERTICAL_DENSITY_SCALE = 1.0f / 28.0f;

	private static final double PLATE_WARP_BLOCKS = 120.0;
	private static final double MOUNTAIN_WARP_BLOCKS = 85.0;
	private static final double RIVER_WARP_MACRO_BLOCKS = 145.0;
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

	// Macro plate tectonics & oceanic island shield plateaus
	private final Noise warpXNoise;
	private final Noise warpZNoise;
	private final Noise macroContinentNoise;
	private final Noise regionalContinentNoise;
	private final Noise islandSwellNoise;
	private final Noise coastalCliffNoise;

	// Multi-octave plains, hillocks, badlands gullies, and erosional detail (eliminates flat contour saucers!)
	private final Noise rollingHillsNoise;
	private final Noise mesoscaleDetailNoise;
	private final Noise erosionGullyNoise;
	private final Noise microSurfaceNoise;

	// Fold-belt mountains, broad foothills, rocky ridgelines, spurs, and talus
	private final Noise mountainBeltNoise;
	private final Noise mountainProminenceNoise;
	private final Noise mountainRidgePrimary;
	private final Noise mountainRidgeSecondary;
	private final Noise mountainSpurNoise;
	private final Noise mountainErosionNoise;
	private final Noise foothillsNoise;

	// Stratovolcano radial pyroclastic gullies
	private final Noise volcanoRadialNoise;

	// Synoptic wind & regional climate (exact same block coordinate frame as terrain!)
	private final Noise windAngleNoise;
	private final Noise temperatureMacroNoise;
	private final Noise temperatureDetailNoise;
	private final Noise humidityMacroNoise;
	private final Noise humidityDetailNoise;

	// Karst provinces (broad flat-topped inland mesas & rounded coastal limestone hills — zero thin pillars)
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

	// 3D crags/overhangs on steep cliffs & rare mountain/karst cave mouths
	private final Noise cliff3DNoise;
	private final Noise caveMouthGateNoise;

	/**
	 * Compiles a deterministic tectonic world model bound to the given {@link DensityFunction.CompileContext}.
	 */
	public TectonicWorldModel(DensityFunction.CompileContext ctx) {
		this.modelId = NEXT_MODEL_ID.getAndIncrement();
		RandomSource vRand = ctx.createRandom(Identifier.fromNamespaceAndPath("flmc", "volcano_cells"));
		this.volcanoSeed = vRand.nextLong();

		// Macro tectonic warp (wavelength ~ 1500-2400 blocks, warp 120 blocks -> strictly non-folding Jacobian < 0.25)
		this.warpXNoise = createNoise(ctx, "warp_x", -10, 1.0, 0.55, 0.25);
		this.warpZNoise = createNoise(ctx, "warp_z", -10, 1.0, 0.55, 0.25);

		// Continents (~2800-4500 blocks) & peninsulas (~700-1200 blocks) + smooth submarine island shields (~600 blocks)
		this.macroContinentNoise = createNoise(ctx, "continent_macro", -11, 1.4, 1.05, 0.7, 0.4, 0.2);
		this.regionalContinentNoise = createNoise(ctx, "continent_regional", -9, 1.0, 0.65, 0.35, 0.18);
		this.islandSwellNoise = createNoise(ctx, "island_swell", -9, 1.0, 0.45);
		this.coastalCliffNoise = createNoise(ctx, "coastal_cliffs", -9, 1.0, 0.55, 0.25);

		// Multi-octave landform & erosion detail across 250 -> 120 -> 55 -> 24 -> 14 block scales!
		this.rollingHillsNoise = createNoise(ctx, "rolling_hills", -8, 1.0, 0.65, 0.38, 0.20);
		this.mesoscaleDetailNoise = createNoise(ctx, "mesoscale_detail", -6, 1.0, 0.60, 0.32, 0.16);
		this.erosionGullyNoise = createNoise(ctx, "erosion_gully", -6, 1.0, 0.55, 0.28);
		this.microSurfaceNoise = createNoise(ctx, "micro_surface", -4, 1.0, 0.45);

		// Expressive multi-octave mountain chains, craggy ridges, spurs, and erosional valleys
		this.mountainBeltNoise = createNoise(ctx, "mountain_belt", -10, 1.25, 0.80, 0.42);
		this.mountainProminenceNoise = createNoise(ctx, "mountain_prominence", -11, 1.0, 0.5);
		this.mountainRidgePrimary = createNoise(ctx, "mountain_ridge_a", -8, 1.0, 0.55, 0.28);
		this.mountainRidgeSecondary = createNoise(ctx, "mountain_ridge_b", -7, 1.0, 0.52, 0.26);
		this.mountainSpurNoise = createNoise(ctx, "mountain_spur", -6, 1.0, 0.50, 0.24);
		this.mountainErosionNoise = createNoise(ctx, "mountain_erosion", -5, 1.0, 0.48);
		this.foothillsNoise = createNoise(ctx, "foothills", -7, 1.0, 0.60, 0.32, 0.16);

		this.volcanoRadialNoise = createNoise(ctx, "volcano_radial", -6, 1.0, 0.55, 0.25);

		// Climate in exact block coordinates (~2600-4000 block zones with natural 150-300 block organic borders)
		this.windAngleNoise = createNoise(ctx, "wind_angle", -12, 1.0, 0.45);
		this.temperatureMacroNoise = createNoise(ctx, "temperature_macro", -11, 1.5, 0.85, 0.42, 0.20);
		this.temperatureDetailNoise = createNoise(ctx, "temperature_detail", -8, 1.0, 0.50, 0.25);
		this.humidityMacroNoise = createNoise(ctx, "humidity_macro", -11, 1.4, 0.85, 0.45, 0.22);
		this.humidityDetailNoise = createNoise(ctx, "humidity_detail", -8, 1.0, 0.55, 0.28);

		// Broad karst mesas & coastal limestone hills (~160-320 block widths, zero thin pillars!)
		this.karstProvinceNoise = createNoise(ctx, "karst_province", -10, 1.2, 0.65);
		this.mesaCaprockNoise = createNoise(ctx, "karst_mesa", -7, 1.0, 0.48);
		this.coastalKarstHillNoise = createNoise(ctx, "karst_coastal_hills", -7, 1.0, 0.45);

		// Hydrology (~1600-block major river basins)
		this.riverWarpXNoise = createNoise(ctx, "river_warp_x", -10, 1.0, 0.55, 0.25);
		this.riverWarpZNoise = createNoise(ctx, "river_warp_z", -10, 1.0, 0.55, 0.25);
		this.riverNetworkNoise = createNoise(ctx, "river_network", -10, 1.25, 0.32);
		this.lakeBasinNoise = createNoise(ctx, "lake_basin", -9, 1.1, 0.55);
		this.lakeIslandNoise = createNoise(ctx, "lake_islands", -7, 1.0, 0.50, 0.22);
		this.swampBasinNoise = createNoise(ctx, "swamp_basin", -9, 1.1, 0.55);

		// 3D rocky crags on cliffs & rare mountain cave mouths
		this.cliff3DNoise = createNoise(ctx, "cliff_3d", -5, 1.0, 0.52, 0.24);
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
		double wx = sx + this.warpXNoise.get(sx * 0.55, sz * 0.55) * PLATE_WARP_BLOCKS;
		double wz = sz + this.warpZNoise.get(sx * 0.55, sz * 0.55) * PLATE_WARP_BLOCKS;

		float macro = this.macroContinentNoise.get(wx * 0.55, wz * 0.55);
		float regional = this.regionalContinentNoise.get(wx * 0.68, wz * 0.68);
		return GeoMath.clampFinite(macro * 0.80f + regional * 0.30f + 0.05f, -1.15f, 1.0f, 0.0f);
	}

	private float sampleContinentField(double blockX, double blockZ, float invContScale) {
		float plateCont = sampleMacroPlateField(blockX, blockZ, invContScale);
		if (plateCont < -0.22f) {
			double sx = blockX * invContScale;
			double sz = blockZ * invContScale;
			float swell = this.islandSwellNoise.get(sx * 0.65, sz * 0.65);
			// Smooth C2 submarine plateau swell: wide 250-450 block underwater base for every oceanic island
			float islandShield = GeoMath.smootherstep(0.36f, 0.88f, swell);
			float deepOceanFactor = GeoMath.smootherstep(-0.22f, -0.60f, plateCont);
			plateCont += islandShield * deepOceanFactor * 0.62f;
		}
		return GeoMath.clampFinite(plateCont, -1.15f, 1.0f, 0.0f);
	}

	private float sampleMountainBarrier(double blockX, double blockZ, float cont) {
		if (cont < -0.14f) {
			return 0.0f;
		}
		double wx = blockX + this.warpXNoise.get(blockX * 0.65, blockZ * 0.65) * MOUNTAIN_WARP_BLOCKS;
		double wz = blockZ + this.warpZNoise.get(blockX * 0.65, blockZ * 0.65) * MOUNTAIN_WARP_BLOCKS;

		float beltRaw = this.mountainBeltNoise.get(wx * 0.58, wz * 0.58);
		float foldBelt = GeoMath.roundedRidge(beltRaw, 1.18f);
		float beltMask = GeoMath.smootherstep(0.34f, 0.86f, foldBelt);
		float inlandGate = GeoMath.smootherstep(-0.12f, 0.22f, cont);
		return beltMask * inlandGate;
	}

	private void computeColumn(int blockX, int blockZ, TectonicColumn out) {
		FlmcConfig cfg = FlmcConfig.get();
		float invContScale = 1.0f / cfg.continentScale;
		float invClimScale = 1.0f / cfg.climateScale;

		double x = (double) blockX;
		double z = (double) blockZ;

		// 1. Continents & Bathymetry (100% C2-continuous across [-1.15 .. +1.0] — ZERO piecewise if/else jumps!)
		float macroPlateCont = sampleMacroPlateField(x, z, invContScale);
		float cont = sampleContinentField(x, z, invContScale);

		// Multi-octave landform & erosion signals (natural scale, eliminates giant flat contour saucers!)
		float rolling = this.rollingHillsNoise.get(x * 0.72, z * 0.72);
		float mesoDetail = this.mesoscaleDetailNoise.get(x * 0.78, z * 0.78);
		float gullyCrest = GeoMath.craggyRidge(this.erosionGullyNoise.get(x * 0.70, z * 0.70), 1.28f);
		float microDetail = this.microSurfaceNoise.get(x * 0.68, z * 0.68);

		// Smooth C2 bathymetry-to-continent elevation curve (no branch boundaries anywhere!)
		float shelfRise = GeoMath.smootherstep(-1.05f, -0.46f, cont) * 34.0f;       // -10 -> +24
		float slopeRise = GeoMath.smootherstep(-0.50f, -0.14f, cont) * 30.0f;       // +24 -> +54
		float shoreRise = GeoMath.smootherstep(-0.18f, 0.06f, cont) * 13.5f;        // +54 -> +67.5 (crosses 63 at cont ~ -0.03)
		float interiorRise = GeoMath.smootherstep(0.04f, 0.86f, cont) * 18.0f;      // +67.5 -> +85.5
		float smoothBase = -10.0f + shelfRise + slopeRise + shoreRise + interiorRise;

		// Coastal cliffs / headlands: smoothly rise at the shore AND blend gradually inland (NEVER dropping at cont=0.08!)
		float cliffRaw = this.coastalCliffNoise.get(x * 0.62, z * 0.62);
		float mountainBarrier = sampleMountainBarrier(x, z, cont);
		float headlandCoastEnvelope = GeoMath.smootherstep(-0.15f, 0.01f, cont)
			* (1.0f - GeoMath.smootherstep(0.10f, 0.46f, cont))
			* GeoMath.smootherstep(-0.22f, -0.04f, macroPlateCont);
		float cliffStrength = GeoMath.smootherstep(0.24f, 0.62f, cliffRaw + mountainBarrier * 0.42f);
		float coastalCliffMask = cliffStrength * headlandCoastEnvelope;
		float headlandAdd = coastalCliffMask * (16.0f + Math.max(0.0f, cliffRaw) * 15.0f + mesoDetail * 2.5f);

		// Land vs Ocean detail modulation: rich multi-octave rolling relief on land, smooth underwater ocean floor
		float landDetailGate = GeoMath.smootherstep(-0.08f, 0.14f, cont);
		float oceanFloorRelief = rolling * 2.8f * (1.0f - landDetailGate);
		// Multi-scale plains & hillocks: rolling hills + mesoscale erosion + micro texture (zero 1-block contour saucers!)
		float inlandHilliness = GeoMath.smootherstep(0.10f, 0.55f, cont) * (0.45f + 0.55f * Math.max(0.0f, rolling));
		float landRelief = landDetailGate * (
			rolling * (3.2f + 5.5f * inlandHilliness)
				+ mesoDetail * (1.4f + 2.6f * inlandHilliness)
				+ (gullyCrest - 0.5f) * (1.8f + 3.8f * inlandHilliness)
				+ microDetail * 0.75f
		);

		float baseElev = smoothBase + headlandAdd + oceanFloorRelief + landRelief;

		// 2. Expressive Multi-Octave Mountain Ranges & Broad Foothills (craggy ridgelines without 1-block needles, Y ~ 160-220)
		double mwx = x + this.warpXNoise.get(x * 0.75, z * 0.75) * MOUNTAIN_WARP_BLOCKS;
		double mwz = z + this.warpZNoise.get(x * 0.75, z * 0.75) * MOUNTAIN_WARP_BLOCKS;

		float foothillGate = GeoMath.smootherstep(0.01f, 0.46f, mountainBarrier) * GeoMath.smootherstep(-0.05f, 0.14f, cont);
		float foothillWave = 0.5f + 0.5f * this.foothillsNoise.get(mwx * 0.72, mwz * 0.72);
		float foothillErosion = (0.65f + 0.35f * gullyCrest) * foothillWave;
		float foothillAdd = foothillGate * (8.0f + 22.0f * foothillErosion + mesoDetail * 3.2f) * cfg.mountainHeightScale;

		// Primary & secondary craggy alpine ridges + lateral spurs + erosional gullies carved into flanks
		float r1 = GeoMath.craggyRidge(this.mountainRidgePrimary.get(mwx * 0.64, mwz * 0.64), 1.24f);
		float r2 = GeoMath.craggyRidge(this.mountainRidgeSecondary.get(mwx * 1.12 + 240.0, mwz * 1.12 - 170.0), 1.28f);
		float spurs = GeoMath.craggyRidge(this.mountainSpurNoise.get(x * 0.88, z * 0.88), 1.32f);
		float flankGully = GeoMath.craggyRidge(this.mountainErosionNoise.get(x * 0.82, z * 0.82), 1.35f);

		// Musgrave-style ridged multifractal with flank gully carving so mountains have natural broken ridgelines & screes
		float rawAlpine = r1 * 0.56f + (r1 * r2) * 0.25f + (r1 * spurs) * 0.14f + (r1 * flankGully) * 0.09f;
		// Flank gully erosion carves natural chutes on mid-slopes while keeping main ridge crests intact
		float midSlopeMask = rawAlpine * (1.0f - rawAlpine) * 4.0f;
		float erodedAlpine = Math.max(0.0f, rawAlpine - midSlopeMask * (1.0f - flankGully) * 0.14f);
		// Gentle upper-shoulder compression prevents excessive 290+ needle spikes while keeping rocky ridge character
		float shapedAlpine = erodedAlpine / (1.0f + 0.22f * erodedAlpine);

		float prominenceRaw = this.mountainProminenceNoise.get(x * 0.55, z * 0.55);
		float superPeakBonus = GeoMath.smootherstep(0.36f, 0.82f, prominenceRaw) * 24.0f;

		float alpineEnvelope = GeoMath.smootherstep(0.14f, 0.86f, mountainBarrier);
		float alpineAmplitude = (106.0f + superPeakBonus) * cfg.mountainHeightScale;
		float mountainAdd = foothillAdd + alpineEnvelope * (shapedAlpine * alpineAmplitude + mesoDetail * 3.5f + microDetail * 1.2f);

		float elevWithMountains = GeoMath.softMin(baseElev + mountainAdd, cfg.maxMountainElevation, 12.0f);

		// 3. Orographic Rain Shadow (same block-coordinate frame as mountainBarrier!)
		float rainShadow = 0.0f;
		if (cfg.enableRainShadow && cont > -0.15f) {
			float windAngle = this.windAngleNoise.get(x * 0.45, z * 0.45) * (float) Math.PI;
			double ux = Math.cos(windAngle);
			double uz = Math.sin(windAngle);

			float assumedInland = Math.max(cont, 0.20f);
			float b1 = sampleMountainBarrier(x - ux * 160.0, z - uz * 160.0, assumedInland);
			float b2 = sampleMountainBarrier(x - ux * 340.0, z - uz * 340.0, assumedInland);
			float b3 = sampleMountainBarrier(x - ux * 540.0, z - uz * 540.0, assumedInland);
			float upwindWall = Math.max(b1, Math.max(b2 * 0.92f, b3 * 0.80f));

			float aheadBarrier = sampleMountainBarrier(x + ux * 100.0, z + uz * 100.0, assumedInland);
			float windwardSlope = aheadBarrier - b1;

			float leewardDry = Math.max(0.0f, upwindWall - mountainBarrier * 0.65f) * 0.62f;
			float windwardWet = Math.max(0.0f, windwardSlope) * 0.54f;
			rainShadow = GeoMath.clampFinite((windwardWet - leewardDry) * cfg.rainShadowStrength, -0.52f, 0.36f, 0.0f);
		}

		// 4. Synchronized Temperature & Humidity (warped by exact same tectonic plate warp so biomes follow landforms!)
		double cwx = (x + this.warpXNoise.get(x * 0.55, z * 0.55) * 65.0) * invClimScale;
		double cwz = (z + this.warpZNoise.get(x * 0.55, z * 0.55) * 65.0) * invClimScale;

		float rawTemp = this.temperatureMacroNoise.get(cwx * 0.52, cwz * 0.52) * 0.84f
			+ this.temperatureDetailNoise.get(cwx * 0.72, cwz * 0.72) * 0.18f;
		float rawVeg = this.humidityMacroNoise.get(cwx * 0.52, cwz * 0.52) * 0.82f
			+ this.humidityDetailNoise.get(cwx * 0.75, cwz * 0.75) * 0.20f
			+ rainShadow;

		// 5. Stratovolcanoes (smooth submarine pedestals in oceans, pyroclastic gullies on flanks)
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

		// 6. Broad Karst Mesas & Coastal Limestone Hills (wide talus skirts, terraced slopes, ZERO thin pillars!)
		float aridKarstMask = 0.0f;
		float humidKarstMask = 0.0f;
		float karstAdd = 0.0f;
		if (cfg.enableKarst && volcanoProx < 0.05f && mountainBarrier < 0.38f) {
			float kp = this.karstProvinceNoise.get(x * 0.56, z * 0.56);
			float provinceGate = GeoMath.smootherstep(0.32f, 0.64f, kp)
				* (1.0f - GeoMath.smootherstep(0.22f, 0.38f, mountainBarrier));

			if (provinceGate > 0.001f) {
				// Arid inland terraced mesas & canyon plateaus (wide 120-240 block mesas, no thin spikes)
				float aridGate = provinceGate
					* GeoMath.smootherstep(0.18f, 0.36f, macroPlateCont)
					* GeoMath.smootherstep(0.05f, 0.30f, rawTemp)
					* GeoMath.smootherstep(0.0f, -0.24f, rawVeg);

				if (aridGate > 0.001f) {
					float mesaRaw = 0.5f + 0.5f * this.mesaCaprockNoise.get(x * 0.58, z * 0.58);
					float erodedRim = mesaRaw + mesoDetail * 0.05f;
					// 3-tier eroded badlands mesa profile: wide talus apron -> mid bench -> flat caprock plateau
					float talusApron = GeoMath.smootherstep(0.36f, 0.58f, erodedRim) * 11.0f;
					float midBench = GeoMath.smootherstep(0.56f, 0.68f, erodedRim) * 13.0f;
					float caprockTop = GeoMath.smootherstep(0.68f, 0.80f, erodedRim) * 12.0f + microDetail * 0.6f;
					karstAdd += aridGate * (talusApron + midBench + caprockTop) * cfg.karstIntensity;
					aridKarstMask = aridGate * GeoMath.smootherstep(0.42f, 0.66f, erodedRim);
				}

				// Shallow coastal embayment limestone hills (strictly macroPlateCont >= -0.14, never in open ocean!)
				float shallowCoastBand = GeoMath.smootherstep(-0.14f, -0.02f, macroPlateCont)
					* (1.0f - GeoMath.smootherstep(0.10f, 0.24f, macroPlateCont));
				float humidGate = provinceGate
					* shallowCoastBand
					* GeoMath.smootherstep(-0.15f, 0.14f, rawTemp)
					* GeoMath.smootherstep(0.04f, 0.30f, rawVeg);

				if (humidGate > 0.001f) {
					float hillRaw = 0.5f + 0.5f * this.coastalKarstHillNoise.get(x * 0.64, z * 0.64);
					float clusterMod = 0.5f + 0.5f * this.mesaCaprockNoise.get(x * 0.48, z * 0.48);
					float hVal = hillRaw * (0.65f + 0.38f * clusterMod);
					float shelfPedestal = GeoMath.smootherstep(0.32f, 0.56f, hVal) * 10.0f;
					float limestoneCrown = GeoMath.smootherstep(0.54f, 0.78f, hVal) * (16.0f + 14.0f * clusterMod) + mesoDetail * 1.6f;
					karstAdd += humidGate * (shelfPedestal + limestoneCrown) * cfg.karstIntensity;
					humidKarstMask = humidGate * GeoMath.smootherstep(0.44f, 0.68f, hVal);
				}
			}
		}

		float preHydroElev = preKarstElev + karstAdd;

		// 7. Continuous Rivers & Sweeping Glacial U-Valleys (signedriverNoise also drives watershed biome sign smoothly!)
		float riverScaleInv = 1.0f / cfg.riverScale;
		double rwx = x * riverScaleInv
			+ this.riverWarpXNoise.get(x * 0.65, z * 0.65) * RIVER_WARP_MACRO_BLOCKS
			+ this.warpXNoise.get(x * 1.6, z * 1.6) * RIVER_WARP_MEANDER_BLOCKS;
		double rwz = z * riverScaleInv
			+ this.riverWarpZNoise.get(x * 0.65, z * 0.65) * RIVER_WARP_MACRO_BLOCKS
			+ this.warpZNoise.get(x * 1.6, z * 1.6) * RIVER_WARP_MEANDER_BLOCKS;

		float signedRiver = this.riverNetworkNoise.get(rwx * 0.54, rwz * 0.54);
		float riverSignal = Math.abs(signedRiver);
		float riverLandGate = GeoMath.smootherstep(-0.10f, 0.04f, cont)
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
				// Keep subtle natural bank detail along wide valley floors
				float valleyFloorTarget = 64.5f + mountainRelief * 2.5f + microDetail * 0.5f;
				if (postHydroElev > valleyFloorTarget) {
					postHydroElev = GeoMath.lerp(postHydroElev, valleyFloorTarget, valleyInfluence);
				}
			}

			float channelThreshold = 0.0145f + 0.0035f * (1.0f - mountainRelief);
			if (riverSignal < channelThreshold) {
				float ct = riverSignal / channelThreshold;
				float bedProfile = 1.0f - GeoMath.smootherstep(0.0f, 1.0f, ct);
				float riverBedY = 56.8f + 1.4f * mountainRelief;
				postHydroElev = GeoMath.lerp(postHydroElev, GeoMath.softMin(postHydroElev, riverBedY, 2.5f), bedProfile * riverLandGate);
				float inlandBiomeGate = GeoMath.smootherstep(0.0f, 0.08f, cont);
				riverChannelMask = bedProfile * inlandBiomeGate * (1.0f - GeoMath.smootherstep(0.15f, 0.40f, volcanoProx));
			}
		}

		// 8. Large Inland Lakes with Gently Sloped Islands (fully C2-blended)
		float lakeMask = 0.0f;
		if (cfg.lakeFrequency > 0.01f) {
			float lakeDomainGate = GeoMath.smootherstep(0.15f, 0.28f, cont)
				* (1.0f - GeoMath.smootherstep(0.10f, 0.24f, mountainBarrier))
				* (1.0f - GeoMath.smootherstep(0.02f, 0.12f, volcanoProx))
				* (1.0f - GeoMath.smootherstep(0.05f, 0.22f, valleyInfluence))
				* (1.0f - GeoMath.smootherstep(0.04f, 0.16f, aridKarstMask));

			if (lakeDomainGate > 0.001f) {
				float lb = this.lakeBasinNoise.get(x * 0.58, z * 0.58);
				float lakeThresh = 0.54f - 0.10f * (cfg.lakeFrequency - 1.0f);
				float lakeGate = GeoMath.smootherstep(lakeThresh, lakeThresh + 0.22f, lb) * lakeDomainGate;

				if (lakeGate > 0.001f) {
					float deepFactor = GeoMath.smootherstep(lakeThresh + 0.04f, lakeThresh + 0.26f, lb);
					float lakeBed = GeoMath.lerp(59.5f, 49.5f, deepFactor) + mesoDetail * 1.1f;

					float islandRaw = this.lakeIslandNoise.get(x * 0.82, z * 0.82);
					float islandMound = GeoMath.smootherstep(0.28f, 0.68f, islandRaw) * deepFactor;
					float targetY = GeoMath.lerp(lakeBed, 66.8f + islandRaw * 3.0f + microDetail * 0.6f, islandMound);

					postHydroElev = GeoMath.lerp(postHydroElev, targetY, lakeGate);
					lakeMask = lakeGate * (1.0f - islandMound);
				}
			}
		}

		// 9. Lowland Swamps (100% smooth domain gating, zero hard if cutoffs!)
		float swampDomainGate = GeoMath.smootherstep(0.02f, 0.11f, cont)
			* (1.0f - GeoMath.smootherstep(0.38f, 0.52f, cont))
			* (1.0f - GeoMath.smootherstep(0.03f, 0.11f, mountainBarrier))
			* (1.0f - GeoMath.smootherstep(0.02f, 0.10f, volcanoProx))
			* (1.0f - GeoMath.smootherstep(0.08f, 0.25f, lakeMask))
			* (1.0f - GeoMath.smootherstep(0.02f, 0.10f, aridKarstMask))
			* GeoMath.smootherstep(-0.28f, 0.02f, rawTemp)
			* GeoMath.smootherstep(0.08f, 0.30f, rawVeg);

		float swampMask = 0.0f;
		if (swampDomainGate > 0.001f) {
			float sb = this.swampBasinNoise.get(x * 0.58, z * 0.58);
			swampMask = GeoMath.smootherstep(0.32f, 0.58f, sb) * swampDomainGate;
			if (swampMask > 0.001f) {
				float marshY = 62.7f + rolling * 0.8f + microDetail * 0.45f;
				postHydroElev = GeoMath.lerp(postHydroElev, marshY, swampMask * 0.85f);
			}
		}

		float finalSurfaceY = GeoMath.clampFinite(postHydroElev, MIN_WORLD_SURFACE_Y, MAX_WORLD_SURFACE_Y, SEA_LEVEL);

		// 10. Strictly Coherent, Smooth Multi-Noise Biome Routers (ZERO hard threshold jumps or mid-slope sign flips!)
		// Elevation lapse-rate cooling + valley moisture coupling so biome borders follow natural topography & rain shadow!
		float heightAboveSnow = Math.max(0.0f, (finalSurfaceY - 126.0f) / 92.0f) * (1.0f - volcanoProx * 0.85f);
		float riverValleyMoisture = valleyInfluence * 0.12f * (1.0f - aridKarstMask);
		float plateauDryness = GeoMath.smootherstep(88.0f, 128.0f, finalSurfaceY) * GeoMath.smootherstep(0.05f, 0.35f, rawTemp) * 0.08f;

		float tempRouter = GeoMath.clampFinite(rawTemp - heightAboveSnow * 0.44f + volcanoCrater * 0.45f, -1.0f, 1.0f, 0.0f);
		float vegRouter = GeoMath.clampFinite(rawVeg + riverValleyMoisture - plateauDryness - volcanoProx * 0.28f, -1.0f, 1.0f, 0.0f);

		// Smooth C2 continentalness router (maps gradual beaches into [-0.185..-0.11] and keeps inland lakes/swamps inland)
		float beachMapping = GeoMath.lerp(-0.185f, 0.05f, GeoMath.smootherstep(-0.18f, 0.04f, cont));
		float beachZoneWeight = GeoMath.smootherstep(-0.24f, -0.15f, cont)
			* (1.0f - GeoMath.smootherstep(0.01f, 0.10f, cont))
			* (1.0f - GeoMath.smootherstep(0.25f, 0.55f, coastalCliffMask));
		float contRouter = GeoMath.lerp(cont, beachMapping, beachZoneWeight);
		// Ensure inland terrain stays cleanly >= 0.04 without a step jump at cont=0.03
		float inlandFloorBoost = GeoMath.smootherstep(-0.01f, 0.08f, cont) * Math.max(0.0f, 0.05f - contRouter);
		contRouter = GeoMath.clampFinite(contRouter + inlandFloorBoost, -1.15f, 1.0f, 0.0f);

		// Smooth erosion router: low on mountains/cliffs/karst, medium on rolling plains, high ONLY in lowland swamp basins
		float relief = GeoMath.clamp01(Math.max(
			mountainBarrier,
			Math.max(volcanoProx * 0.90f, Math.max(coastalCliffMask * 0.80f, Math.max(aridKarstMask, humidKarstMask)))
		));
		float baseErosion = GeoMath.lerp(0.22f + rolling * 0.12f, -0.88f, GeoMath.smootherstep(0.0f, 0.82f, relief));
		baseErosion = GeoMath.lerp(baseErosion, Math.min(baseErosion, -0.56f), GeoMath.smootherstep(0.25f, 0.60f, coastalCliffMask));
		float surfaceErosion = GeoMath.clampFinite(GeoMath.lerp(baseErosion, 0.74f, swampMask), -1.0f, 1.0f, 0.0f);

		// Smooth watershed-aligned Ridges (Weirdness) router:
		// Sign comes smoothly from signedRiver so weirdness ONLY crosses 0.0 inside actual river channels!
		// Zero arbitrary sign flips across dry hillsides, savannas, or badlands!
		float watershedSign = GeoMath.smoothSign(signedRiver, 1.0e-5f);
		float peakMag = GeoMath.lerp(0.22f + Math.abs(rolling) * 0.24f, 0.72f + 0.22f * shapedAlpine, relief);
		peakMag = GeoMath.lerp(peakMag, Math.clamp(peakMag, 0.16f, 0.36f), swampMask);
		float signedWatershedRidges = watershedSign * Math.clamp(peakMag, 0.14f, 0.96f);
		// Smoothly steer rocky coastal cliffs toward negative low weirdness (-0.14) for stony_shore
		float cliffAdjustedRidges = GeoMath.lerp(signedWatershedRidges, -0.14f, GeoMath.smootherstep(0.32f, 0.68f, coastalCliffMask));
		float surfaceRidges = GeoMath.clampFinite(GeoMath.lerp(cliffAdjustedRidges, 0.0f, riverChannelMask), -1.0f, 1.0f, 0.2f);

		out.surfaceElevation = finalSurfaceY;
		out.preliminarySurface = Math.clamp(finalSurfaceY - PRELIMINARY_SURFACE_OFFSET, -58.0f, 252.0f);
		out.continentsRouter = contRouter;
		out.surfaceErosion = surfaceErosion;
		out.surfaceRidges = surfaceRidges;
		out.temperatureRouter = tempRouter;
		out.vegetationRouter = vegRouter;
		out.mountainMask = mountainBarrier;
		out.reliefFactor = relief;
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
	 * Smooth, Beardifier-calibrated 3D terrain density (pre-cave, pre-squeeze).
	 * Adds natural 3D rock crags on high-relief mountain faces and coastal cliffs while keeping village plains
	 * and ocean floors smooth and continuous.
	 */
	public float sampleTerrain3D(TectonicColumn col, int blockX, int blockY, int blockZ) {
		float cliffIntensity = Math.max(col.reliefFactor, Math.max(col.coastalCliffMask, col.humidKarstMask));
		float overhangAmp = 0.35f + 2.60f * GeoMath.smootherstep(0.15f, 0.80f, cliffIntensity);
		overhangAmp *= (1.0f - 0.85f * Math.max(col.swampMask, col.riverMask));
		// Zero 3D overhang blobs underwater in open oceans
		overhangAmp *= GeoMath.smootherstep(48.0f, 66.0f, col.surfaceElevation);

		float ledge3D = this.cliff3DNoise.get(blockX * 0.65, blockY * 0.85, blockZ * 0.65) * overhangAmp;
		float effectiveSurface = col.surfaceElevation + ledge3D;

		float rawDensity = (effectiveSurface - (float) blockY) * TERRAIN_VERTICAL_DENSITY_SCALE;
		return GeoMath.clampFinite(rawDensity, -4.0f, 4.0f, 0.0f);
	}

	/**
	 * Continuous cave roof seal: completely seals the top 34 blocks beneath oceans, rivers, lakes, and all
	 * low-relief village-eligible plains ({@code reliefFactor < 0.28}) so narrow caves/sinkholes never cut under
	 * village foundations, while allowing rare dramatic cavern entrances on rugged mountain and karst flanks.
	 */
	public float sampleCaveRoofSeal3D(TectonicColumn col, int blockX, int blockY, int blockZ) {
		float depthBelow = col.surfaceElevation - blockY;
		if (depthBelow > 38.0f) {
			return 0.0f;
		}
		float verticalSeal = 1.0f - GeoMath.smootherstep(12.0f, 38.0f, depthBelow);

		// Never allow surface cave mouths in water basins or on gentle plains where villages/structures spawn!
		float ruggedEntranceEligibility = GeoMath.smootherstep(68.0f, 82.0f, col.surfaceElevation)
			* GeoMath.smootherstep(0.26f, 0.48f, col.reliefFactor)
			* (1.0f - col.riverMask)
			* (1.0f - col.swampMask);

		if (ruggedEntranceEligibility <= 0.001f) {
			return verticalSeal * 1.65f;
		}

		float mouthNoise = this.caveMouthGateNoise.get(blockX * 0.62, blockY * 0.30, blockZ * 0.62);
		float karstBonus = (col.aridKarstMask + col.humidKarstMask) * 0.08f;
		float mouthOpen = GeoMath.smootherstep(0.58f - karstBonus, 0.74f - karstBonus, mouthNoise) * ruggedEntranceEligibility;

		return verticalSeal * (1.0f - mouthOpen) * 1.65f;
	}
}
