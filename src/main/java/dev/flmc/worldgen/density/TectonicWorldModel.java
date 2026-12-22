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
 * Thread-safe, seed-deterministic tectonic and hydrological Overworld terrain model for Minecraft 26.4.1.
 * <p>
 * All noise samplers are immutable once constructed from {@link DensityFunction.CompileContext}, and per-column
 * 2D results are cached in a fixed-size, zero-reference {@link ThreadLocal} primitive table for lock-free
 * multi-threaded chunk generation (including C2ME).
 */
public final class TectonicWorldModel {
	public static final float SEA_LEVEL = 63.0f;

	/**
	 * Matches Minecraft's native quart-coordinate input scale (0.25 blocks^-1) so octave wavelengths span
	 * realistic multi-hundred-block landforms without steep high-frequency spikes or ocean pillars.
	 */
	private static final double QUART_SCALE = 0.25;

	private static final float MIN_WORLD_SURFACE_Y = -36.0f;
	private static final float MAX_WORLD_SURFACE_Y = 256.0f;
	private static final float PRELIMINARY_SURFACE_OFFSET = 4.0f;
	private static final float TERRAIN_VERTICAL_DENSITY_SCALE = 1.0f / 32.0f;

	private static final double PLATE_WARP_AMPLITUDE_QUARTS = 36.0;
	private static final double MOUNTAIN_WARP_AMPLITUDE_QUARTS = 24.0;
	private static final double RIVER_WARP_MACRO_QUARTS = 42.0;
	private static final double RIVER_WARP_MEANDER_QUARTS = 8.0;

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

	// Tectonic plates & bathymetry
	private final Noise warpXNoise;
	private final Noise warpZNoise;
	private final Noise macroContinentNoise;
	private final Noise regionalContinentNoise;
	private final Noise islandSwellNoise;
	private final Noise inlandUndulationNoise;
	private final Noise coastalCliffNoise;

	// Fold-belt mountains, broad foothills, and regional prominence
	private final Noise mountainBeltNoise;
	private final Noise mountainProminenceNoise;
	private final Noise mountainRidgePrimary;
	private final Noise mountainRidgeSecondary;
	private final Noise mountainSpurNoise;
	private final Noise foothillsNoise;

	// Stratovolcano radial gully modulation
	private final Noise volcanoRadialNoise;

	// Synoptic wind & climate zones
	private final Noise windAngleNoise;
	private final Noise temperatureMacroNoise;
	private final Noise temperatureDetailNoise;
	private final Noise humidityMacroNoise;
	private final Noise humidityDetailNoise;

	// Karst provinces (inland mesas & shallow-bay limestone hills)
	private final Noise karstProvinceNoise;
	private final Noise mesaCaprockNoise;
	private final Noise coastalKarstHillNoise;

	// Hydrology (rivers, glacial troughs, lakes with islands, lowland swamps)
	private final Noise riverWarpXNoise;
	private final Noise riverWarpZNoise;
	private final Noise riverNetworkNoise;
	private final Noise lakeBasinNoise;
	private final Noise lakeIslandNoise;
	private final Noise swampBasinNoise;

	// Subtle 3D rock ledges & rare surface cave mouths
	private final Noise cliff3DNoise;
	private final Noise caveMouthGateNoise;

	/**
	 * Compiles a deterministic tectonic world model bound to the given {@link DensityFunction.CompileContext}.
	 */
	public TectonicWorldModel(DensityFunction.CompileContext ctx) {
		this.modelId = NEXT_MODEL_ID.getAndIncrement();
		RandomSource vRand = ctx.createRandom(Identifier.fromNamespaceAndPath("flmc", "volcano_cells"));
		this.volcanoSeed = vRand.nextLong();

		this.warpXNoise = createNoise(ctx, "warp_x", -9, 1.0, 0.5);
		this.warpZNoise = createNoise(ctx, "warp_z", -9, 1.0, 0.5);
		this.macroContinentNoise = createNoise(ctx, "continent_macro", -10, 1.4, 1.0, 0.65, 0.35);
		this.regionalContinentNoise = createNoise(ctx, "continent_regional", -8, 1.0, 0.6, 0.3);
		// Broad 2-octave submarine plateau swell so ocean islands always have wide conical underwater shelves (never pillars)
		this.islandSwellNoise = createNoise(ctx, "island_swell", -8, 1.0, 0.45);
		this.inlandUndulationNoise = createNoise(ctx, "inland_undulation", -7, 1.0, 0.45);
		this.coastalCliffNoise = createNoise(ctx, "coastal_cliffs", -8, 1.0, 0.5);

		this.mountainBeltNoise = createNoise(ctx, "mountain_belt", -9, 1.2, 0.75, 0.35);
		this.mountainProminenceNoise = createNoise(ctx, "mountain_prominence", -10, 1.0, 0.5);
		this.mountainRidgePrimary = createNoise(ctx, "mountain_ridge_a", -7, 1.0, 0.48);
		this.mountainRidgeSecondary = createNoise(ctx, "mountain_ridge_b", -6, 1.0, 0.42);
		this.mountainSpurNoise = createNoise(ctx, "mountain_spur", -5, 1.0, 0.35);
		this.foothillsNoise = createNoise(ctx, "foothills", -7, 1.0, 0.5);

		this.volcanoRadialNoise = createNoise(ctx, "volcano_radial", -6, 1.0, 0.45);

		this.windAngleNoise = createNoise(ctx, "wind_angle", -11, 1.0, 0.4);
		this.temperatureMacroNoise = createNoise(ctx, "temperature_macro", -10, 1.5, 0.75, 0.35);
		this.temperatureDetailNoise = createNoise(ctx, "temperature_detail", -7, 1.0, 0.35);
		this.humidityMacroNoise = createNoise(ctx, "humidity_macro", -10, 1.4, 0.8, 0.35);
		this.humidityDetailNoise = createNoise(ctx, "humidity_detail", -7, 1.0, 0.4);

		this.karstProvinceNoise = createNoise(ctx, "karst_province", -9, 1.2, 0.6);
		this.mesaCaprockNoise = createNoise(ctx, "karst_mesa", -6, 1.0, 0.5);
		this.coastalKarstHillNoise = createNoise(ctx, "karst_coastal_hills", -6, 1.0, 0.45);

		this.riverWarpXNoise = createNoise(ctx, "river_warp_x", -9, 1.0, 0.5);
		this.riverWarpZNoise = createNoise(ctx, "river_warp_z", -9, 1.0, 0.5);
		this.riverNetworkNoise = createNoise(ctx, "river_network", -9, 1.2, 0.3);
		this.lakeBasinNoise = createNoise(ctx, "lake_basin", -8, 1.1, 0.5);
		this.lakeIslandNoise = createNoise(ctx, "lake_islands", -6, 1.0, 0.45);
		this.swampBasinNoise = createNoise(ctx, "swamp_basin", -8, 1.1, 0.5);

		this.cliff3DNoise = createNoise(ctx, "cliff_3d", -6, 1.0, 0.4);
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

	/**
	 * Evaluates macro continentalness without small islands (used to classify continental vs oceanic tectonic settings).
	 */
	private float sampleMacroPlateField(double blockX, double blockZ, float invContScale) {
		double qx = blockX * QUART_SCALE * invContScale;
		double qz = blockZ * QUART_SCALE * invContScale;
		double wx = qx + this.warpXNoise.get(qx * 0.45, qz * 0.45) * PLATE_WARP_AMPLITUDE_QUARTS;
		double wz = qz + this.warpZNoise.get(qx * 0.45, qz * 0.45) * PLATE_WARP_AMPLITUDE_QUARTS;

		float macro = this.macroContinentNoise.get(wx * 0.55, wz * 0.55);
		float regional = this.regionalContinentNoise.get(wx * 0.65, wz * 0.65);
		return GeoMath.clampFinite(macro * 0.82f + regional * 0.28f + 0.05f, -1.15f, 1.0f, 0.0f);
	}

	/**
	 * Evaluates full continentalness including broad submarine swells and gently sloped island archipelagos.
	 */
	private float sampleContinentField(double blockX, double blockZ, float invContScale) {
		float plateCont = sampleMacroPlateField(blockX, blockZ, invContScale);
		if (plateCont < -0.24f) {
			double qx = blockX * QUART_SCALE * invContScale;
			double qz = blockZ * QUART_SCALE * invContScale;
			float swell = this.islandSwellNoise.get(qx * 0.70, qz * 0.70);
			// Wide C2 submarine shield swell: lifts abyssal floor gradually onto a broad shelf and occasional gentle island
			float islandShield = GeoMath.smootherstep(0.34f, 0.88f, swell);
			float deepOceanFactor = GeoMath.smootherstep(-0.24f, -0.62f, plateCont);
			plateCont += islandShield * deepOceanFactor * 0.64f;
		}
		return GeoMath.clampFinite(plateCont, -1.15f, 1.0f, 0.0f);
	}

	/**
	 * Evaluates tectonic mountain fold-belt envelope {@code [0..1]} at {@code (blockX, blockZ)}.
	 */
	private float sampleMountainBarrier(double blockX, double blockZ, float cont) {
		if (cont < -0.10f) {
			return 0.0f;
		}
		double qx = blockX * QUART_SCALE;
		double qz = blockZ * QUART_SCALE;
		double wx = qx + this.warpXNoise.get(qx * 0.55, qz * 0.55) * MOUNTAIN_WARP_AMPLITUDE_QUARTS;
		double wz = qz + this.warpZNoise.get(qx * 0.55, qz * 0.55) * MOUNTAIN_WARP_AMPLITUDE_QUARTS;

		float beltRaw = this.mountainBeltNoise.get(wx * 0.52, wz * 0.52);
		float foldBelt = GeoMath.roundedRidge(beltRaw, 1.15f);
		float beltMask = GeoMath.smootherstep(0.36f, 0.88f, foldBelt);
		// Require broad inland margin so mountains rise through wide foothills instead of sheer coastal walls
		float inlandGate = GeoMath.smootherstep(-0.08f, 0.24f, cont);
		return beltMask * inlandGate;
	}

	private void computeColumn(int blockX, int blockZ, TectonicColumn out) {
		FlmcConfig cfg = FlmcConfig.get();
		float invContScale = 1.0f / cfg.continentScale;
		float invClimScale = 1.0f / cfg.climateScale;

		double x = (double) blockX;
		double z = (double) blockZ;
		double qx = x * QUART_SCALE;
		double qz = z * QUART_SCALE;

		// 1. Continents, Shelves & Deep Oceans (with wide submarine pedestals for every island)
		float macroPlateCont = sampleMacroPlateField(x, z, invContScale);
		float cont = sampleContinentField(x, z, invContScale);

		// 2. Coastal Cliff vs Gradual Beach Mask (restricted strictly to true continental coastlines)
		float cliffRaw = this.coastalCliffNoise.get(qx * 0.65, qz * 0.65);
		float coastalBand = GeoMath.smootherstep(-0.22f, -0.05f, macroPlateCont)
			* (1.0f - GeoMath.smootherstep(0.06f, 0.26f, macroPlateCont));
		float mountainBarrier = sampleMountainBarrier(x, z, cont);
		float coastalCliffMask = GeoMath.smootherstep(0.28f, 0.64f, cliffRaw + mountainBarrier * 0.40f) * coastalBand;

		// 3. Base Continental & Oceanic Bathymetry (gentle slopes, flat structure-friendly lowland plains)
		float undulation = this.inlandUndulationNoise.get(qx * 0.55, qz * 0.55);
		float baseElev;
		if (cont < -0.52f) {
			float t = GeoMath.smootherstep(-1.05f, -0.52f, cont);
			baseElev = GeoMath.lerp(-8.0f, 24.0f, t) + undulation * 3.0f;
		} else if (cont < -0.18f) {
			float t = GeoMath.smootherstep(-0.52f, -0.18f, cont);
			baseElev = GeoMath.lerp(24.0f, 52.0f, t) + undulation * 2.2f;
		} else if (cont < 0.08f) {
			float t = GeoMath.smootherstep(-0.18f, 0.08f, cont);
			float gentleCoast = GeoMath.lerp(52.0f, 66.5f, t) + undulation * 1.1f;
			float cliffRise = GeoMath.smootherstep(-0.14f, 0.06f, cont);
			float steepCoast = GeoMath.lerp(48.0f, 84.0f + Math.max(0.0f, cliffRaw) * 16.0f, cliffRise);
			baseElev = GeoMath.lerp(gentleCoast, steepCoast, coastalCliffMask);
		} else {
			float t = GeoMath.smootherstep(0.08f, 0.85f, cont);
			// Low-gradient plains (Y = 66.5 .. 78) so villages and surface structures sit naturally flat
			baseElev = GeoMath.lerp(66.5f, 78.0f, t) + undulation * (2.2f + 2.8f * t);
		}

		// 4. Broad Foothills & Rounded Mountain Ranges (peaks Y = 160-210, rare super-peaks <= 236)
		double mwqx = qx + this.warpXNoise.get(qx * 0.60, qz * 0.60) * MOUNTAIN_WARP_AMPLITUDE_QUARTS;
		double mwqz = qz + this.warpZNoise.get(qx * 0.60, qz * 0.60) * MOUNTAIN_WARP_AMPLITUDE_QUARTS;

		// Wide rolling piedmont foothills starting gently far out from the main ridge
		float foothillGate = GeoMath.smootherstep(0.02f, 0.48f, mountainBarrier) * GeoMath.smootherstep(-0.02f, 0.16f, cont);
		float foothillWave = 0.5f + 0.5f * this.foothillsNoise.get(mwqx * 0.65, mwqz * 0.65);
		float foothillAdd = foothillGate * (7.0f + 17.0f * foothillWave) * cfg.mountainHeightScale;

		float r1 = GeoMath.roundedRidge(this.mountainRidgePrimary.get(mwqx * 0.56, mwqz * 0.56), 1.18f);
		float r2 = GeoMath.roundedRidge(this.mountainRidgeSecondary.get(mwqx * 0.95 + 80.0, mwqz * 0.95 - 55.0), 1.22f);
		float spurs = GeoMath.roundedRidge(this.mountainSpurNoise.get(qx * 0.75, qz * 0.75), 1.25f);

		float rawAlpine = r1 * 0.62f + (r1 * r2) * 0.25f + (r1 * spurs) * 0.13f;
		// Compress upper third so summits curve gently instead of shooting into vertical needles
		float softenedAlpine = rawAlpine / (1.0f + 0.24f * rawAlpine);

		float prominenceRaw = this.mountainProminenceNoise.get(qx * 0.45, qz * 0.45);
		float superPeakBonus = GeoMath.smootherstep(0.38f, 0.82f, prominenceRaw) * 26.0f;

		float alpineEnvelope = GeoMath.smootherstep(0.16f, 0.88f, mountainBarrier);
		float alpineAmplitude = (104.0f + superPeakBonus) * cfg.mountainHeightScale;
		float mountainAdd = foothillAdd + alpineEnvelope * softenedAlpine * alpineAmplitude;

		float elevWithMountains = GeoMath.softMin(baseElev + mountainAdd, cfg.maxMountainElevation, 12.0f);

		// 5. Orographic Rain Shadow
		float rainShadow = 0.0f;
		if (cfg.enableRainShadow && cont > -0.15f) {
			float windAngle = this.windAngleNoise.get(qx * 0.35, qz * 0.35) * (float) Math.PI;
			double ux = Math.cos(windAngle);
			double uz = Math.sin(windAngle);

			float assumedInland = Math.max(cont, 0.20f);
			float b1 = sampleMountainBarrier(x - ux * 200.0, z - uz * 200.0, assumedInland);
			float b2 = sampleMountainBarrier(x - ux * 420.0, z - uz * 420.0, assumedInland);
			float b3 = sampleMountainBarrier(x - ux * 680.0, z - uz * 680.0, assumedInland);
			float upwindWall = Math.max(b1, Math.max(b2 * 0.92f, b3 * 0.80f));

			float aheadBarrier = sampleMountainBarrier(x + ux * 120.0, z + uz * 120.0, assumedInland);
			float windwardSlope = aheadBarrier - b1;

			float leewardDry = Math.max(0.0f, upwindWall - mountainBarrier * 0.65f) * 0.60f;
			float windwardWet = Math.max(0.0f, windwardSlope) * 0.52f;
			rainShadow = GeoMath.clampFinite((windwardWet - leewardDry) * cfg.rainShadowStrength, -0.52f, 0.36f, 0.0f);
		}

		// 6. Regional Temperature & Humidity
		float rawTemp = this.temperatureMacroNoise.get(qx * 0.44 * invClimScale, qz * 0.44 * invClimScale) * 0.84f
			+ this.temperatureDetailNoise.get(qx * 0.72 * invClimScale, qz * 0.72 * invClimScale) * 0.18f;
		float rawVeg = this.humidityMacroNoise.get(qx * 0.44 * invClimScale, qz * 0.44 * invClimScale) * 0.82f
			+ this.humidityDetailNoise.get(qx * 0.76 * invClimScale, qz * 0.76 * invClimScale) * 0.20f
			+ rainShadow;

		// 7. Stratovolcanoes (with wide submarine shield pedestals for oceanic volcanic islands)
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

		// 8. Karst Regions (strictly inland mesas & shallow coastal bays — NEVER in open ocean!)
		float aridKarstMask = 0.0f;
		float humidKarstMask = 0.0f;
		float karstAdd = 0.0f;
		if (cfg.enableKarst && volcanoProx < 0.05f && mountainBarrier < 0.38f) {
			float kp = this.karstProvinceNoise.get(qx * 0.52, qz * 0.52);
			float provinceGate = GeoMath.smootherstep(0.34f, 0.66f, kp)
				* (1.0f - GeoMath.smootherstep(0.22f, 0.38f, mountainBarrier));

			if (provinceGate > 0.001f) {
				// Inland Arid Plateau Mesas & Buttes (broad talus apron + flat caprock)
				float aridGate = provinceGate
					* GeoMath.smootherstep(0.20f, 0.38f, macroPlateCont)
					* GeoMath.smootherstep(0.06f, 0.32f, rawTemp)
					* GeoMath.smootherstep(0.0f, -0.25f, rawVeg);

				if (aridGate > 0.001f) {
					float mesaRaw = 0.5f + 0.5f * this.mesaCaprockNoise.get(qx * 0.72, qz * 0.72);
					float detail = this.coastalKarstHillNoise.get(qx * 1.15, qz * 1.15) * 0.06f;
					float m = mesaRaw + detail;
					float talusPedestal = GeoMath.smootherstep(0.42f, 0.64f, m) * 14.0f;
					float caprockWall = GeoMath.smootherstep(0.62f, 0.75f, m) * 28.0f;
					karstAdd += aridGate * (talusPedestal + caprockWall) * cfg.karstIntensity;
					aridKarstMask = aridGate * GeoMath.smoothstep(0.48f, 0.68f, m);
				}

				// Shallow Coastal Embayment Karst Hills (strictly macroPlateCont >= -0.14 so open oceans never get pillars!)
				float shallowCoastBand = GeoMath.smootherstep(-0.14f, -0.03f, macroPlateCont)
					* (1.0f - GeoMath.smootherstep(0.10f, 0.24f, macroPlateCont));
				float humidGate = provinceGate
					* shallowCoastBand
					* GeoMath.smootherstep(-0.15f, 0.14f, rawTemp)
					* GeoMath.smootherstep(0.04f, 0.30f, rawVeg);

				if (humidGate > 0.001f) {
					float hillRaw = 0.5f + 0.5f * this.coastalKarstHillNoise.get(qx * 0.85, qz * 0.85);
					float clusterMod = 0.5f + 0.5f * this.mesaCaprockNoise.get(qx * 0.55, qz * 0.55);
					float hVal = hillRaw * (0.65f + 0.40f * clusterMod);
					// Broad conical submarine/coastal shelf base + rounded limestone crown
					float shelfPedestal = GeoMath.smootherstep(0.36f, 0.58f, hVal) * 10.0f;
					float limestoneCrown = GeoMath.smootherstep(0.55f, 0.76f, hVal) * (18.0f + 16.0f * clusterMod);
					karstAdd += humidGate * (shelfPedestal + limestoneCrown) * cfg.karstIntensity;
					humidKarstMask = humidGate * GeoMath.smoothstep(0.48f, 0.68f, hVal);
				}
			}
		}

		float preHydroElev = preKarstElev + karstAdd;

		// 9. Rare Continuous Rivers & Broad Parabolic Glacial Valleys
		float riverScaleInv = 1.0f / cfg.riverScale;
		double rqx = qx * riverScaleInv
			+ this.riverWarpXNoise.get(qx * 0.60, qz * 0.60) * RIVER_WARP_MACRO_QUARTS
			+ this.warpXNoise.get(qx * 1.45, qz * 1.45) * RIVER_WARP_MEANDER_QUARTS;
		double rqz = qz * riverScaleInv
			+ this.riverWarpZNoise.get(qx * 0.60, qz * 0.60) * RIVER_WARP_MACRO_QUARTS
			+ this.warpZNoise.get(qx * 1.45, qz * 1.45) * RIVER_WARP_MEANDER_QUARTS;

		float riverSignal = Math.abs(this.riverNetworkNoise.get(rqx * 0.52, rqz * 0.52));
		float riverLandGate = GeoMath.smootherstep(-0.10f, 0.04f, cont)
			* (1.0f - GeoMath.smootherstep(0.08f, 0.35f, volcanoProx));

		float postHydroElev = preHydroElev;
		float riverChannelMask = 0.0f;
		float valleyInfluence = 0.0f;

		if (riverLandGate > 0.001f) {
			float mountainRelief = GeoMath.clamp01((preHydroElev - 70.0f) / 95.0f);
			float valleyThreshold = 0.055f + 0.085f * mountainRelief;
			if (riverSignal < valleyThreshold) {
				float vt = riverSignal / valleyThreshold;
				float uProfile = GeoMath.smootherstep(0.0f, 1.0f, vt);
				valleyInfluence = (1.0f - uProfile) * riverLandGate;
				float valleyFloorTarget = 64.5f + mountainRelief * 2.5f;
				if (postHydroElev > valleyFloorTarget) {
					postHydroElev = GeoMath.lerp(postHydroElev, valleyFloorTarget, valleyInfluence);
				}
			}

			float channelThreshold = 0.015f + 0.0035f * (1.0f - mountainRelief);
			if (riverSignal < channelThreshold) {
				float ct = riverSignal / channelThreshold;
				float bedProfile = 1.0f - GeoMath.smootherstep(0.0f, 1.0f, ct);
				float riverBedY = 56.8f + 1.4f * mountainRelief;
				postHydroElev = GeoMath.lerp(postHydroElev, Math.min(postHydroElev, riverBedY), bedProfile * riverLandGate);
				float inlandBiomeGate = GeoMath.smootherstep(0.0f, 0.08f, cont);
				riverChannelMask = bedProfile * inlandBiomeGate * (1.0f - GeoMath.smoothstep(0.15f, 0.40f, volcanoProx));
			}
		}

		// 10. Large Inland Lakes with Gently Sloped Islands
		float lakeMask = 0.0f;
		if (cfg.lakeFrequency > 0.01f && cont > 0.16f && mountainBarrier < 0.22f && volcanoProx < 0.05f && valleyInfluence < 0.18f && aridKarstMask < 0.08f) {
			float lb = this.lakeBasinNoise.get(qx * 0.58, qz * 0.58);
			float lakeThresh = 0.54f - 0.10f * (cfg.lakeFrequency - 1.0f);
			float lakeGate = GeoMath.smootherstep(lakeThresh, lakeThresh + 0.22f, lb)
				* GeoMath.smootherstep(0.16f, 0.28f, cont)
				* (1.0f - GeoMath.smootherstep(0.10f, 0.22f, mountainBarrier))
				* (1.0f - GeoMath.smootherstep(0.04f, 0.18f, valleyInfluence));

			if (lakeGate > 0.001f) {
				float deepFactor = GeoMath.smootherstep(lakeThresh + 0.04f, lakeThresh + 0.26f, lb);
				float lakeBed = GeoMath.lerp(59.5f, 49.5f, deepFactor);

				float islandRaw = this.lakeIslandNoise.get(qx * 0.95, qz * 0.95);
				float islandMound = GeoMath.smootherstep(0.26f, 0.68f, islandRaw) * deepFactor;
				float targetY = GeoMath.lerp(lakeBed, 66.8f + islandRaw * 2.5f, islandMound);

				postHydroElev = GeoMath.lerp(postHydroElev, targetY, lakeGate);
				lakeMask = lakeGate * (1.0f - islandMound);
			}
		}

		// 11. Lowland Swamps (flat, low-lying marsh basins separated from rugged hills)
		float swampMask = 0.0f;
		if (cont > 0.03f && cont < 0.52f && mountainBarrier < 0.10f && volcanoProx < 0.05f && lakeMask < 0.15f && aridKarstMask < 0.05f) {
			float sb = this.swampBasinNoise.get(qx * 0.56, qz * 0.56);
			float swampGate = GeoMath.smootherstep(0.34f, 0.58f, sb)
				* GeoMath.smootherstep(0.03f, 0.11f, cont)
				* (1.0f - GeoMath.smootherstep(0.40f, 0.52f, cont))
				* (1.0f - GeoMath.smootherstep(0.03f, 0.10f, mountainBarrier))
				* GeoMath.smootherstep(-0.28f, 0.02f, rawTemp)
				* GeoMath.smootherstep(0.08f, 0.30f, rawVeg);

			if (swampGate > 0.001f) {
				float marshY = 62.7f + undulation * 1.0f;
				postHydroElev = GeoMath.lerp(postHydroElev, marshY, swampGate * 0.85f);
				swampMask = swampGate;
			}
		}

		float finalSurfaceY = GeoMath.clampFinite(postHydroElev, MIN_WORLD_SURFACE_Y, MAX_WORLD_SURFACE_Y, SEA_LEVEL);

		// 12. Multi-Noise Biome Routers (keep flatland village biomes off steep mountains, volcanoes, cliffs, and karst)
		float heightAboveSnow = Math.max(0.0f, (finalSurfaceY - 128.0f) / 95.0f) * (1.0f - volcanoProx * 0.85f);
		float tempRouter = GeoMath.clampFinite(rawTemp - heightAboveSnow * 0.44f + volcanoCrater * 0.45f, -1.0f, 1.0f, 0.0f);
		float vegRouter = GeoMath.clampFinite(rawVeg - volcanoProx * 0.28f, -1.0f, 1.0f, 0.0f);

		float contRouter = cont;
		if (cont > -0.18f && cont < 0.03f && coastalCliffMask < 0.35f) {
			float beachT = GeoMath.smootherstep(-0.18f, 0.03f, cont);
			contRouter = GeoMath.lerp(-0.185f, -0.05f, beachT);
		} else if (cont >= 0.03f) {
			contRouter = Math.max(0.04f, cont);
		}

		float relief = GeoMath.clamp01(Math.max(
			mountainBarrier,
			Math.max(volcanoProx * 0.90f, Math.max(coastalCliffMask * 0.80f, Math.max(aridKarstMask, humidKarstMask)))
		));
		float baseErosion = GeoMath.lerp(0.24f + undulation * 0.12f, -0.88f, GeoMath.smootherstep(0.0f, 0.82f, relief));
		if (coastalCliffMask > 0.35f) {
			baseErosion = Math.min(baseErosion, -0.55f);
		}
		float surfaceErosion = GeoMath.clampFinite(GeoMath.lerp(baseErosion, 0.74f, swampMask), -1.0f, 1.0f, 0.0f);

		float ridgeSign = this.mountainBeltNoise.get(qx * 0.46 + 220.0, qz * 0.46 - 170.0) >= 0.0f ? 1.0f : -1.0f;
		float peakMag = GeoMath.lerp(0.22f + Math.abs(undulation) * 0.22f, 0.72f + 0.22f * softenedAlpine, relief);
		if (coastalCliffMask > 0.40f) {
			ridgeSign = -1.0f;
			peakMag = 0.12f;
		}
		if (swampMask > 0.30f) {
			peakMag = Math.clamp(peakMag, 0.14f, 0.36f);
		}
		float nonRiverRidges = ridgeSign * Math.clamp(peakMag, 0.10f, 0.96f);
		float surfaceRidges = GeoMath.clampFinite(GeoMath.lerp(nonRiverRidges, 0.0f, riverChannelMask), -1.0f, 1.0f, 0.2f);

		out.surfaceElevation = finalSurfaceY;
		// Tightly track surface elevation minus topsoil depth so MaterialSystem and Aquifers align with Beardifier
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

				// Use smooth macro-plate field so volcanoes never trigger on small coastal fluctuations
				float centerPlateCont = sampleMacroPlateField(vx, vz, invContScale);
				boolean isOceanicVolcano = centerPlateCont <= VolcanoGrid.OCEANIC_VOLCANO_MAX_CONT;
				boolean isContinentalVolcano = centerPlateCont >= VolcanoGrid.CONTINENTAL_VOLCANO_MIN_CONT;
				if (!isOceanicVolcano && !isContinentalVolcano) {
					continue;
				}

				float dist = (float) Math.sqrt(distSq);
				float radialGully = this.volcanoRadialNoise.get(x * QUART_SCALE * 1.1, z * QUART_SCALE * 1.1) * 0.055f;
				float warpedDist = Math.max(0.0f, dist * (1.0f + radialGully));

				float prox = 1.0f - GeoMath.smootherstep(0.0f, influenceRadius, warpedDist);
				if (prox <= 0.0f) {
					continue;
				}

				// Oceanic volcanic islands rise from a wide submarine shield pedestal (0 .. influenceRadius)
				// before transitioning into the subaerial cone, preventing steep underwater columns.
				float rawSummitY = (isOceanicVolcano ? 158.0f : 178.0f) + 38.0f * GeoMath.hashFloat01(h, 5);
				float summitY = Math.min(rawSummitY, maxElevationCap - 6.0f);
				float apronBaseY = isOceanicVolcano
					? GeoMath.lerp(localBaseElev, 58.0f, GeoMath.smootherstep(influenceRadius, coneRadius * 0.82f, warpedDist))
					: Math.max(72.0f, localBaseElev);

				float coneT = GeoMath.clamp01(1.0f - warpedDist / coneRadius);
				// Gentle S-curved stratovolcano flank: wide apron at base, rounded rim at top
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
	 * so Minecraft 26.4.1 naturally places {@code minecraft:sulfur_caves} under volcanic zones.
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
	 * Uses a gentle {@code 1/32} per-block vertical slope and subtle, low-amplitude 3D cliff detail so
	 * structure Beardifiers adapt smoothly without burying buildings or creating floating shelves.
	 */
	public float sampleTerrain3D(TectonicColumn col, int blockX, int blockY, int blockZ) {
		float overhangAmp = 0.35f + 1.65f * Math.max(col.reliefFactor, Math.max(col.coastalCliffMask, col.humidKarstMask));
		overhangAmp *= (1.0f - 0.80f * Math.max(col.swampMask, col.riverMask));

		float ledge3D = this.cliff3DNoise.get(blockX * QUART_SCALE * 0.9, blockY * QUART_SCALE * 1.1, blockZ * QUART_SCALE * 0.9) * overhangAmp;
		float effectiveSurface = col.surfaceElevation + ledge3D;

		float rawDensity = (effectiveSurface - (float) blockY) * TERRAIN_VERTICAL_DENSITY_SCALE;
		return GeoMath.clampFinite(rawDensity, -4.0f, 4.0f, 0.0f);
	}

	/**
	 * Rare-entrance cave roof seal: suppresses surface swiss-cheese cave holes except at rare major cave mouths.
	 */
	public float sampleCaveRoofSeal3D(TectonicColumn col, int blockX, int blockY, int blockZ) {
		float depthBelow = col.surfaceElevation - blockY;
		if (depthBelow > 34.0f) {
			return 0.0f;
		}
		if (col.surfaceElevation < 66.5f) {
			return 0.95f * (1.0f - GeoMath.smootherstep(18.0f, 34.0f, depthBelow));
		}
		float mouthNoise = this.caveMouthGateNoise.get(blockX * QUART_SCALE * 0.85, blockY * QUART_SCALE * 0.4, blockZ * QUART_SCALE * 0.85);
		float karstBonus = (col.aridKarstMask + col.humidKarstMask) * 0.10f;
		float mouthOpen = GeoMath.smootherstep(0.56f - karstBonus, 0.72f - karstBonus, mouthNoise);

		float nearSurface = 1.0f - GeoMath.smootherstep(10.0f, 34.0f, depthBelow);
		return nearSurface * (1.0f - mouthOpen) * 0.85f;
	}
}
