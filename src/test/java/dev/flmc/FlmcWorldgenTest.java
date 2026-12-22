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
 * Integration tests verifying FLMC 26.4.1 data-pack schemas, mountain height bounds, absence of oceanic pillars,
 * extreme coordinate stability, and multi-threaded determinism on the real Minecraft 26.4.1 worldgen engine.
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
			Optional.of(new KnownPack("flmc", "flmc", "1.0.1"))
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
	void testAllJsonSchemasAndCleanNamespaceLoad() {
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
	}

	@Test
	void testMountainHeightBoundsVolcanoesSulfurCavesAndPreliminarySurface() {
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
				assertTrue(Float.isFinite(elev), () -> "Non-finite elevation at (" + fx + "," + fz + ")");
				assertEquals(elev - 4.0f, prelim, 0.05f, "preliminary_surface_level must stay aligned with surface_elevation - 4");

				minElev = Math.min(minElev, elev);
				maxElev = Math.max(maxElev, elev);

				float rs = rainShadowSampler.sampleValue(x, 64, z);
				minRainShadow = Math.min(minRainShadow, rs);
				maxRainShadow = Math.max(maxRainShadow, rs);

				float dBelow = finalDensitySampler.sampleValue(x, -62, z);
				float dSky = finalDensitySampler.sampleValue(x, 280, z);
				assertTrue(dBelow > 0.0f, () -> "Bedrock floor at Y=-62 must be solid at (" + fx + "," + fz + ")");
				assertTrue(dSky < 0.0f, () -> "Sky ceiling at Y=280 must be air at (" + fx + "," + fz + ")");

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
			"[FLMC v1.0.1 Verification] minElev=%.1f, maxElev=%.1f, rainShadow=[%.3f .. +%.3f], volcano=%s, sulfurCavesUnderVolcano=%s%n",
			minElev, maxElev, minRainShadow, maxRainShadow, foundVolcano, foundSulfurCavesUnderVolcano
		);

		assertTrue(minElev < 20.0f, "Expected deep oceans below Y=20, got minElev=" + minElev);
		assertTrue(maxElev >= 165.0f, "Expected mountain peaks at least Y=165, got maxElev=" + maxElev);
		assertTrue(
			maxElev <= FlmcConfig.get().maxMountainElevation + 2.0f,
			"Mountain peaks must not exceed maxMountainElevation (~236), got maxElev=" + maxElev
		);
		assertTrue(minRainShadow < -0.08f && maxRainShadow > 0.06f, "Expected active windward/leeward rain shadow");
		assertTrue(foundVolcano, "Expected stratovolcanoes to generate");
		assertTrue(foundSulfurCavesUnderVolcano, "Expected Biomes.SULFUR_CAVES beneath stratovolcanoes");
		assertTrue(foundRiverOrLakeBelowSea, "Expected carved river channels / lake basins below sea level");
	}

	@Test
	void testNoIsolatedVerticalPillarsInOcean() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));

		// Scan open ocean columns at 16-block resolution across 12,000 x 12,000 blocks and verify smooth 8-block gradients
		int step = 32;
		int probeOffset = 8;
		float maxAllowed8BlockJumpInOcean = 14.0f;

		for (int x = -6000; x <= 6000; x += step) {
			for (int z = -6000; z <= 6000; z += step) {
				float cont = contSampler.sampleValue(x, 64, z);
				if (cont >= -0.18f) {
					continue;
				}
				float centerElev = elevSampler.sampleValue(x, 64, z);
				float ePosX = elevSampler.sampleValue(x + probeOffset, 64, z);
				float eNegX = elevSampler.sampleValue(x - probeOffset, 64, z);
				float ePosZ = elevSampler.sampleValue(x, 64, z + probeOffset);
				float eNegZ = elevSampler.sampleValue(x, 64, z - probeOffset);

				float maxDelta = Math.max(
					Math.max(Math.abs(centerElev - ePosX), Math.abs(centerElev - eNegX)),
					Math.max(Math.abs(centerElev - ePosZ), Math.abs(centerElev - eNegZ))
				);
				final int fx = x;
				final int fz = z;
				assertTrue(
					maxDelta <= maxAllowed8BlockJumpInOcean,
					() -> String.format(
						"Detected steep ocean spike/pillar at (%d, %d): center=%.1f, 8-block delta=%.1f (cont=%.2f)",
						fx, fz, centerElev, maxDelta, cont
					)
				);
			}
		}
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
				assertTrue(Float.isFinite(elev) && elev >= -40.0f && elev <= 256.0f, "Invalid elevation at (" + x + "," + z + "): " + elev);
				assertTrue(Float.isFinite(cont) && cont >= -1.2f && cont <= 1.0f, "Invalid continents at (" + x + "," + z + "): " + cont);

				for (int y : testYs) {
					float er = erosionSampler.sampleValue(x, y, z);
					float ri = ridgesSampler.sampleValue(x, y, z);
					float fd = finalSampler.sampleValue(x, y, z);
					assertTrue(Float.isFinite(er) && er >= -1.0f && er <= 1.0f);
					assertTrue(Float.isFinite(ri) && ri >= -1.05f && ri <= 1.05f);
					assertTrue(Float.isFinite(fd), "Non-finite final_density at (" + x + "," + y + "," + z + ")");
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
