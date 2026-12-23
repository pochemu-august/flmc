package dev.flmc;

import dev.flmc.config.FlmcConfig;
import dev.flmc.worldgen.density.TectonicFieldFunction;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensitySamplerSet;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration tests verifying FLMC 26.4.1 data-pack schemas, slope continuity (absence of mid-hill vertical cuts),
 * multi-octave local terrain roughness (absence of flat 1-block contour saucers), absence of thin pillars in oceans
 * and badlands/karst, mountain height bounds, extreme coordinate safety, and multi-threaded determinism.
 */
public class FlmcWorldgenTest {
	private static final long TEST_SEED = 26412026L;
	private static RegistryAccess.Frozen worldRegistries;
	private static RandomState randomState;

	@BeforeAll
	static void bootAndLoadDatapack() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		new FlmcMod().onInitialize();

		PackResources vanillaPack = ServerPacksSource.createVanillaPackSource().fullResources();
		PackLocationInfo modPackInfo = new PackLocationInfo(
			"flmc_test",
			Component.literal("FLMC Resources"),
			PackSource.BUILT_IN,
			Optional.of(new KnownPack("flmc", "flmc", "1.0.2"))
		);
		Path resourcesRoot = Path.of("src", "main", "resources").toAbsolutePath();
		assertTrue(resourcesRoot.toFile().isDirectory(), "src/main/resources must exist");
		PackResources modPack = new PathPackResources(modPackInfo, resourcesRoot);

		try (MultiPackResourceManager resourceManager = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(vanillaPack, modPack))) {
			LayeredRegistryAccess<RegistryLayer> baseLayers = RegistryLayer.createRegistryAccess();
			List<Registry.PendingTags<?>> pendingTags = TagLoader.loadTagsForExistingRegistries(
				resourceManager,
				baseLayers.getLayer(RegistryLayer.STATIC)
			);
			List<HolderLookup.RegistryLookup<?>> baseLookups = TagLoader.buildUpdatedLookups(
				baseLayers.getAccessForLoading(RegistryLayer.WORLD),
				pendingTags
			);

			worldRegistries = RegistryDataLoader.load(
				resourceManager,
				baseLookups,
				RegistryDataLoader.WORLD_REGISTRIES,
				Runnable::run
			).join();
		}

		NoiseGeneratorSettings overworld = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS)
			.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);
		HolderGetter<NormalNoise> noiseGetter = worldRegistries.lookupOrThrow(Registries.NOISE);
		randomState = RandomState.createForTesting(noiseGetter, TEST_SEED, overworld);
	}

	@AfterAll
	static void cleanupCaches() {
		TectonicFieldFunction.clearCaches();
	}

	@Test
	void testAllJsonSchemasCarversAndCleanNamespaceLoad() {
		Registry<NoiseGeneratorSettings> settingsReg = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS);
		NoiseGeneratorSettings overworld = settingsReg.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);
		assertEquals(63, overworld.seaLevel(), "Sea level should be 63");
		assertEquals(-64, overworld.noiseSettings().minY());
		assertEquals(384, overworld.noiseSettings().height());

		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		boolean hasOnlyVanillaOrFlmc = dfReg.keySet().stream()
			.allMatch(id -> id.getNamespace().equals("minecraft") || id.getNamespace().equals(FlmcMod.MOD_ID));
		assertTrue(hasOnlyVanillaOrFlmc, "All custom density functions must reside strictly under the flmc namespace");

		Registry<PlacedFeature> pfReg = worldRegistries.lookupOrThrow(Registries.PLACED_FEATURE);
		assertTrue(pfReg.containsKey(FlmcMod.SULFUR_HOT_SPRING_PLACED), "flmc:sulfur_hot_spring placed feature must load");
		assertTrue(FlmcConfig.get().disableVanillaBadlandsPillars, "Vanilla thin badlands pillar suppression must be enabled by default");
	}

	@Test
	void testSlopeContinuityNoVerticalCutsAcrossHillsOrRouters() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));
		DensitySampler.Bound erosionSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("erosion"))));
		DensitySampler.Bound ridgesSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("ridges"))));

		// Walk 1-block-step transects across 8 diverse 4,000-block slices (32,000 adjacent 1-block steps)
		// to verify there are ZERO sudden vertical cliff cuts in elevation or jump discontinuities in biome routers!
		int[] sliceCoords = {-4800, -3100, -1450, -320, 410, 1780, 3250, 5100};
		float maxObserved1BlockElevStep = 0.0f;
		float maxObserved1BlockRidgeStep = 0.0f;

		for (int fixedZ : sliceCoords) {
			float prevElev = elevSampler.sampleValue(-2000, 64, fixedZ);
			float prevCont = contSampler.sampleValue(-2000, 64, fixedZ);
			float prevErosion = erosionSampler.sampleValue(-2000, 64, fixedZ);
			float prevRidges = ridgesSampler.sampleValue(-2000, 64, fixedZ);

			for (int x = -1999; x <= 2000; x++) {
				float elev = elevSampler.sampleValue(x, 64, fixedZ);
				float cont = contSampler.sampleValue(x, 64, fixedZ);
				float erosion = erosionSampler.sampleValue(x, 64, fixedZ);
				float ridges = ridgesSampler.sampleValue(x, 64, fixedZ);

				float dElev = Math.abs(elev - prevElev);
				float dCont = Math.abs(cont - prevCont);
				float dErosion = Math.abs(erosion - prevErosion);
				float dRidges = Math.abs(ridges - prevRidges);

				maxObserved1BlockElevStep = Math.max(maxObserved1BlockElevStep, dElev);
				maxObserved1BlockRidgeStep = Math.max(maxObserved1BlockRidgeStep, dRidges);

				final int fx = x;
				final int fz = fixedZ;
				final float fPrevElev = prevElev;
				assertTrue(
					dElev <= 3.5f,
					() -> String.format("Vertical knife-cut discontinuity in surface_elevation at (%d, %d): %.2f -> %.2f (step=%.2f)", fx, fz, fPrevElev, elev, dElev)
				);
				assertTrue(
					dCont <= 0.08f,
					() -> String.format("Discontinuity in continents router at (%d, %d): step=%.3f", fx, fz, dCont)
				);
				assertTrue(
					dErosion <= 0.12f,
					() -> String.format("Discontinuity in erosion router at (%d, %d): step=%.3f", fx, fz, dErosion)
				);
				assertTrue(
					dRidges <= 0.25f,
					() -> String.format("Sign-flip discontinuity in ridges router at (%d, %d): step=%.3f", fx, fz, dRidges)
				);

				prevElev = elev;
				prevCont = cont;
				prevErosion = erosion;
				prevRidges = ridges;
			}
		}

		System.out.printf(
			"[FLMC v1.0.2 Continuity] max1BlockElevStep=%.2f blocks, max1BlockRidgeStep=%.3f%n",
			maxObserved1BlockElevStep, maxObserved1BlockRidgeStep
		);
	}

	@Test
	void testLocalTerrainRoughnessNoFlatContourSaucers() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));

		// Measure local 16-block second-difference curvature |H(x+16) - 2*H(x) + H(x-16)| across inland patches.
		// Over-stretched contour saucers have near-zero local curvature (< 0.10 blocks); alive multi-octave terrain has > 0.45 blocks.
		double curvatureSum = 0.0;
		int inlandSamples = 0;

		for (int x = -8000; x <= 8000; x += 64) {
			for (int z = -8000; z <= 8000; z += 64) {
				if (contSampler.sampleValue(x, 64, z) < 0.18f) {
					continue;
				}
				float hCenter = elevSampler.sampleValue(x, 64, z);
				if (hCenter < 65.0f) {
					continue;
				}
				float hEast = elevSampler.sampleValue(x + 16, 64, z);
				float hWest = elevSampler.sampleValue(x - 16, 64, z);
				float hNorth = elevSampler.sampleValue(x, 64, z - 16);
				float hSouth = elevSampler.sampleValue(x, 64, z + 16);

				float curvX = Math.abs(hEast - 2.0f * hCenter + hWest);
				float curvZ = Math.abs(hSouth - 2.0f * hCenter + hNorth);
				curvatureSum += 0.5 * (curvX + curvZ);
				inlandSamples++;
			}
		}

		assertTrue(inlandSamples > 500, "Expected sufficient inland sample columns");
		double meanLocalCurvature = curvatureSum / inlandSamples;
		System.out.printf("[FLMC v1.0.2 Roughness] inlandSamples=%d, mean16BlockCurvature=%.3f blocks%n", inlandSamples, meanLocalCurvature);
		assertTrue(
			meanLocalCurvature >= 0.45,
			"Inland terrain is too flat/saucer-like (expected multi-octave local curvature >= 0.45, got " + meanLocalCurvature + ")"
		);
	}

	@Test
	void testNoThinPillarsInOceanOrBadlandsKarst() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));
		DensitySampler.Bound aridKarstSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("arid_karst_mask"))));
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));

		int probeRadius = 6;
		for (int x = -7500; x <= 7500; x += 24) {
			for (int z = -7500; z <= 7500; z += 24) {
				float cont = contSampler.sampleValue(x, 64, z);
				float aridKarst = aridKarstSampler.sampleValue(x, 64, z);
				boolean isOcean = cont < -0.18f;
				boolean isBadlandsKarst = aridKarst > 0.15f;
				if (!isOcean && !isBadlandsKarst) {
					continue;
				}

				float center = elevSampler.sampleValue(x, 64, z);
				float n1 = elevSampler.sampleValue(x + probeRadius, 64, z);
				float n2 = elevSampler.sampleValue(x - probeRadius, 64, z);
				float n3 = elevSampler.sampleValue(x, 64, z + probeRadius);
				float n4 = elevSampler.sampleValue(x, 64, z - probeRadius);

				// An isolated thin vertical pillar stands sharply higher than ALL 4 surrounding neighbors at 6 blocks distance
				float maxNeighbor = Math.max(Math.max(n1, n2), Math.max(n3, n4));
				float isolatedSpikeProminence = center - maxNeighbor;
				final int fx = x;
				final int fz = z;
				assertTrue(
					isolatedSpikeProminence <= 8.5f,
					() -> String.format(
						"Detected thin isolated pillar at (%d, %d) [ocean=%s, karst=%.2f]: center=%.1f, maxNeighborAt6m=%.1f",
						fx, fz, isOcean, aridKarst, center, maxNeighbor
					)
				);

				if (isOcean) {
					float maxOceanDelta = Math.max(
						Math.max(Math.abs(center - n1), Math.abs(center - n2)),
						Math.max(Math.abs(center - n3), Math.abs(center - n4))
					);
					assertTrue(
						maxOceanDelta <= 12.0f,
						() -> String.format("Steep underwater wall in open ocean at (%d, %d): 6-block delta=%.1f", fx, fz, maxOceanDelta)
					);
				}
			}
		}
	}

	@Test
	void testMountainHeightBoundsVolcanoesSulfurCavesAndSealedPlainsCaves() {
		Registry<NoiseGeneratorSettings> settingsReg = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		Registry<MultiNoiseBiomeSourceParameterList> paramLists = worldRegistries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);

		NoiseGeneratorSettings overworld = settingsReg.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		Climate.Sampler climateSampler = randomState.createClimateSampler(ctx);

		Holder<MultiNoiseBiomeSourceParameterList> owParams = paramLists.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
		MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromPreset(owParams);

		DensitySampler.Bound surfaceElevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound prelimSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("preliminary_surface_level"))));
		DensitySampler.Bound volcanoProxSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("volcano_proximity"))));
		DensitySampler.Bound rainShadowSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("rain_shadow"))));
		DensitySampler.Bound finalDensitySampler = samplers.get(overworld.noiseRouter().finalDensity());

		float minElev = Float.POSITIVE_INFINITY;
		float maxElev = Float.NEGATIVE_INFINITY;
		float minRainShadow = Float.POSITIVE_INFINITY;
		float maxRainShadow = Float.NEGATIVE_INFINITY;
		boolean foundVolcano = false;
		boolean foundSulfurCavesUnderVolcano = false;
		boolean foundRiverOrLakeBelowSea = false;

		for (int x = -12000; x <= 12000; x += 96) {
			for (int z = -12000; z <= 12000; z += 96) {
				final int fx = x;
				final int fz = z;
				float elev = surfaceElevSampler.sampleValue(x, 64, z);
				float prelim = prelimSampler.sampleValue(x, 64, z);
				assertTrue(Float.isFinite(elev));
				assertEquals(elev - 4.0f, prelim, 0.05f);

				minElev = Math.min(minElev, elev);
				maxElev = Math.max(maxElev, elev);

				float rs = rainShadowSampler.sampleValue(x, 64, z);
				minRainShadow = Math.min(minRainShadow, rs);
				maxRainShadow = Math.max(maxRainShadow, rs);

				float dBelow = finalDensitySampler.sampleValue(x, -62, z);
				float dSky = finalDensitySampler.sampleValue(x, 280, z);
				assertTrue(dBelow > 0.0f, () -> "Bedrock floor at Y=-62 must be solid at (" + fx + "," + fz + ")");
				assertTrue(dSky < 0.0f, () -> "Sky ceiling at Y=280 must be air at (" + fx + "," + fz + ")");

				// Verify low-altitude plains foundations (66..82) have solid ground 6 blocks beneath surface (no shallow cave holes under villages!)
				if (elev >= 67.0f && elev <= 80.0f && volcanoProxSampler.sampleValue(x, 64, z) < 0.05f) {
					int foundationY = Math.round(elev) - 7;
					float foundationDensity = finalDensitySampler.sampleValue(x, foundationY, z);
					assertTrue(
						foundationDensity > 0.0f,
						() -> String.format("Shallow cave/trench breached plains foundation at (%d, %d, %d): density=%.3f", fx, foundationY, fz, foundationDensity)
					);
				}

				if (elev > 54.0f && elev < 60.0f) {
					foundRiverOrLakeBelowSea = true;
				}

				float vProx = volcanoProxSampler.sampleValue(x, 64, z);
				if (vProx > 0.55f) {
					foundVolcano = true;
					for (int testY = 0; testY <= 48; testY += 16) {
						Holder<Biome> ugBiome = biomeSource.getNoiseBiome(climateSampler.sample(x >> 2, testY >> 2, z >> 2));
						if (ugBiome.is(Biomes.SULFUR_CAVES)) {
							foundSulfurCavesUnderVolcano = true;
						}
					}
				}
			}
		}

		System.out.printf(
			"[FLMC v1.0.2 Verification] minElev=%.1f, maxElev=%.1f, rainShadow=[%.3f .. +%.3f], volcano=%s, sulfurCavesUnderVolcano=%s%n",
			minElev, maxElev, minRainShadow, maxRainShadow, foundVolcano, foundSulfurCavesUnderVolcano
		);

		assertTrue(minElev < 20.0f, "Expected deep oceans below Y=20, got minElev=" + minElev);
		assertTrue(maxElev >= 165.0f, "Expected mountain peaks at least Y=165, got maxElev=" + maxElev);
		assertTrue(maxElev <= FlmcConfig.get().maxMountainElevation + 2.0f, "Mountain peaks must stay <= maxMountainElevation, got " + maxElev);
		assertTrue(minRainShadow < -0.08f && maxRainShadow > 0.06f, "Expected active windward/leeward rain shadow");
		assertTrue(foundVolcano, "Expected stratovolcanoes to generate");
		assertTrue(foundSulfurCavesUnderVolcano, "Expected Biomes.SULFUR_CAVES beneath stratovolcanoes");
		assertTrue(foundRiverOrLakeBelowSea, "Expected carved river channels / lake basins below sea level");
	}

	@Test
	void testExtremeCoordinatesFiniteAndBounded() {
		Registry<NoiseGeneratorSettings> settingsReg = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		NoiseGeneratorSettings overworld = settingsReg.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);

		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));
		DensitySampler.Bound erosionSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("erosion"))));
		DensitySampler.Bound ridgesSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("ridges"))));
		DensitySampler.Bound finalSampler = samplers.get(overworld.noiseRouter().finalDensity());

		int[] extremeCoords = {0, -1, 1, -1_250_000, 1_250_000, -12_000_000, 12_000_000, -29_999_984, 29_999_984};
		int[] testYs = {-64, -32, 0, 63, 128, 220, 319};

		for (int x : extremeCoords) {
			for (int z : extremeCoords) {
				float elev = elevSampler.sampleValue(x, 64, z);
				float cont = contSampler.sampleValue(x, 64, z);
				assertTrue(Float.isFinite(elev) && elev >= -40.0f && elev <= 256.0f);
				assertTrue(Float.isFinite(cont) && cont >= -1.2f && cont <= 1.0f);

				for (int y : testYs) {
					float er = erosionSampler.sampleValue(x, y, z);
					float ri = ridgesSampler.sampleValue(x, y, z);
					float fd = finalSampler.sampleValue(x, y, z);
					assertTrue(Float.isFinite(er) && er >= -1.0f && er <= 1.0f);
					assertTrue(Float.isFinite(ri) && ri >= -1.05f && ri <= 1.05f);
					assertTrue(Float.isFinite(fd));
				}
			}
		}
	}

	@Test
	void testMultiThreadedDeterminismAndThreadSafety() throws Exception {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound erosionSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("erosion"))));

		int sampleCount = 256;
		float[] expectedElev = new float[sampleCount];
		float[] expectedErosion = new float[sampleCount];
		for (int i = 0; i < sampleCount; i++) {
			int x = (i - 128) * 137;
			int z = (i - 128) * -251;
			expectedElev[i] = elevSampler.sampleValue(x, 64, z);
			expectedErosion[i] = erosionSampler.sampleValue(x, 24, z);
		}

		int threads = 8;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		try {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < threads; t++) {
				final int threadIdx = t;
				tasks.add(() -> {
					for (int round = 0; round < 6; round++) {
						for (int i = 0; i < sampleCount; i++) {
							int idx = (i + threadIdx * 31 + round * 17) % sampleCount;
							int x = (idx - 128) * 137;
							int z = (idx - 128) * -251;
							assertEquals(expectedElev[idx], elevSampler.sampleValue(x, 64, z), 0.0f);
							assertEquals(expectedErosion[idx], erosionSampler.sampleValue(x, 24, z), 0.0f);
						}
					}
					return null;
				});
			}
			for (Future<Void> f : pool.invokeAll(tasks)) {
				f.get();
			}
		} finally {
			pool.shutdownNow();
		}
	}
}
