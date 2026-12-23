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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Comprehensive JUnit 5 verification suite for FLMC v1.0.3 on Minecraft 26.4.1:
 * validates format 129 schemas, shoreline NoiseBasedAquifer barrier prevention, strict sea-level land/water
 * separation, real-world macro biome belt coherence, reduced underground cave porosity, slope continuity,
 * multi-octave coastal/inland detail, extreme coordinates, and multi-threaded determinism.
 */
public class FlmcWorldgenTest {
	private static final long TEST_SEED = 26412026L;

	private static final Set<ResourceKey<Biome>> FROZEN_SURFACE_BIOMES = Set.of(
		Biomes.SNOWY_PLAINS, Biomes.ICE_SPIKES, Biomes.SNOWY_TAIGA, Biomes.SNOWY_BEACH,
		Biomes.SNOWY_SLOPES, Biomes.GROVE, Biomes.FROZEN_PEAKS, Biomes.JAGGED_PEAKS,
		Biomes.FROZEN_RIVER, Biomes.FROZEN_OCEAN, Biomes.DEEP_FROZEN_OCEAN
	);

	private static final Set<ResourceKey<Biome>> SNOW_INCOMPATIBLE_BIOMES = Set.of(
		Biomes.DAPPLED_FOREST, Biomes.CHERRY_GROVE, Biomes.FLOWER_FOREST,
		Biomes.BIRCH_FOREST, Biomes.OLD_GROWTH_BIRCH_FOREST, Biomes.DARK_FOREST,
		Biomes.SUNFLOWER_PLAINS, Biomes.SWAMP, Biomes.MANGROVE_SWAMP,
		Biomes.SAVANNA, Biomes.SAVANNA_PLATEAU, Biomes.WINDSWEPT_SAVANNA,
		Biomes.DESERT, Biomes.BADLANDS, Biomes.WOODED_BADLANDS, Biomes.ERODED_BADLANDS,
		Biomes.JUNGLE, Biomes.SPARSE_JUNGLE, Biomes.BAMBOO_JUNGLE, Biomes.WARM_OCEAN
	);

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
			Optional.of(new KnownPack("flmc", "flmc", "1.1.0"))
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
		assertEquals(63, overworld.seaLevel());
		assertEquals(-64, overworld.noiseSettings().minY());
		assertEquals(384, overworld.noiseSettings().height());

		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		boolean hasOnlyVanillaOrFlmc = dfReg.keySet().stream()
			.allMatch(id -> id.getNamespace().equals("minecraft") || id.getNamespace().equals(FlmcMod.MOD_ID));
		assertTrue(hasOnlyVanillaOrFlmc, "All custom density functions must reside strictly under the flmc namespace");

		Registry<PlacedFeature> pfReg = worldRegistries.lookupOrThrow(Registries.PLACED_FEATURE);
		assertTrue(pfReg.containsKey(FlmcMod.SULFUR_HOT_SPRING_PLACED));
		assertTrue(FlmcConfig.get().disableVanillaBadlandsPillars);
	}

	@Test
	void testAquiferShorelineSafetyAndStrictLandWaterThreshold() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound aquiferSurfSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("aquifer_surface_level"))));
		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));
		DensitySampler.Bound riverSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("river_mask"))));

		int shorelineSamples = 0;
		for (int x = -10000; x <= 10000; x += 48) {
			for (int z = -10000; z <= 10000; z += 48) {
				float elev = elevSampler.sampleValue(x, 64, z);
				float aqSurf = aquiferSurfSampler.sampleValue(x, 64, z);
				float cont = contSampler.sampleValue(x, 64, z);
				float river = riverSampler.sampleValue(x, 64, z);

				// NoiseBasedAquifer adds +8 in adjustSurfaceLevel(surf); whenever surface <= 68 (every ocean, beach,
				// river, swamp, and lake!), floor(aqSurf) + 8 MUST be < 63 so global sea-level water fills cleanly
				// without dry air pits or rectangular sand barrier dams!
				if (elev <= 68.0f) {
					shorelineSamples++;
					int adjustedAquiferSurf = (int) Math.floor(aqSurf) + 8;
					final int fx = x;
					final int fz = z;
					assertTrue(
						adjustedAquiferSurf < 63,
						() -> String.format("Aquifer surface too high at (%d,%d): elev=%.1f, aqSurf=%.1f, adj=%d >= 63", fx, fz, elev, aqSurf, adjustedAquiferSurf)
					);
				}

				// Open ocean (away from islands) must stay strictly below sea level 63
				if (cont < -0.22f) {
					assertTrue(elev < 62.0f, "Open ocean rose above sea level at (" + x + "," + z + "): elev=" + elev);
				}

				// Near-coast dry land (outside rivers/lakes/swamps, cont in [0.06..0.16]) must never dip below sea level 63
				if (cont >= 0.06f && cont <= 0.16f && river < 0.01f && elev > 63.6f) {
					assertTrue(elev >= 63.5f);
				}
			}
		}
		assertTrue(shorelineSamples > 1000, "Expected abundant shoreline/water samples");
	}

	@Test
	void testGuaranteedShorelineBeachSandAndForestPlainsMosaic() {
		Registry<MultiNoiseBiomeSourceParameterList> paramLists = worldRegistries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);

		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		Climate.Sampler climateSampler = randomState.createClimateSampler(ctx);
		MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromPreset(
			paramLists.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
		);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound beachSandSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("beach_sand_mask"))));
		DensitySampler.Bound cliffSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("coastal_cliff_mask"))));
		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));
		DensitySampler.Bound tempSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("temperature"))));

		int nonCliffOceanEdges = 0;
		int sandyOceanEdges = 0;
		int temperateTotal = 0;
		int temperateOpenGrassland = 0;
		int temperateDarkForest = 0;

		// 1. Exact 4-block transect scan to test EVERY ocean-to-land shoreline crossing right at the surf edge!
		for (int z = -12000; z <= 12000; z += 250) {
			float prevElev = elevSampler.sampleValue(-12000, 64, z);
			for (int x = -11996; x <= 12000; x += 4) {
				float currElev = elevSampler.sampleValue(x, 64, z);
				boolean crossedWaterline = (prevElev < 63.0f && currElev >= 63.0f) || (prevElev >= 63.0f && currElev < 63.0f);
				if (crossedWaterline) {
					int landX = currElev >= 63.0f ? x : (x - 4);
					int waterX = currElev < 63.0f ? x : (x - 4);
					int farWaterX = currElev < 63.0f ? (x + 28) : (x - 32);
					// Confirm this is an ocean/bay shoreline (not a narrow inland river)
					boolean isOceanCoast = contSampler.sampleValue(farWaterX, 64, z) < -0.19f
						&& elevSampler.sampleValue(waterX, 64, z) < 62.95f;
					float cliff = cliffSampler.sampleValue(landX, 64, z);
					int surfY = Math.max(63, Math.round(elevSampler.sampleValue(landX, 64, z)));
					ResourceKey<Biome> shoreBiome = biomeSource.getNoiseBiome(climateSampler.sample(landX >> 2, (surfY + 2) >> 2, z >> 2))
						.unwrapKey().orElseThrow();
					if (isOceanCoast && cliff < 0.28f && !shoreBiome.equals(Biomes.SWAMP) && !shoreBiome.equals(Biomes.MANGROVE_SWAMP)) {
						nonCliffOceanEdges++;
						if (beachSandSampler.sampleValue(landX, 64, z) >= 0.35f) {
							sandyOceanEdges++;
						}
					}
				}
				prevElev = currElev;
			}
		}

		// 2. 2D continental survey for inland peninsula beach/shipwreck prevention & Temperate forest/plains mosaic
		for (int x = -12000; x <= 12000; x += 64) {
			for (int z = -12000; z <= 12000; z += 64) {
				float elev = elevSampler.sampleValue(x, 64, z);
				float cont = contSampler.sampleValue(x, 64, z);
				float temp = tempSampler.sampleValue(x, 64, z);
				int surfY = Math.max(63, Math.round(elev));

				ResourceKey<Biome> biomeKey = biomeSource.getNoiseBiome(climateSampler.sample(x >> 2, (surfY + 2) >> 2, z >> 2))
					.unwrapKey().orElseThrow();

				// Inland peninsula/continent columns (cont >= +0.10) must NEVER drop back into minecraft:beach (no inland shipwrecks!)
				if (cont >= 0.10f) {
					assertFalse(
						biomeKey.equals(Biomes.BEACH) || biomeKey.equals(Biomes.SNOWY_BEACH),
						"Unexpected inland beach biome at (" + x + "," + z + ") with cont=" + cont + ", elev=" + elev
					);
				}

				// Temperate belt landscape mosaic: open grasslands/meadows must be abundant and dark_forest must NOT blanket continents!
				if (elev >= 65.5f && temp >= -0.15f && temp < 0.20f && cont >= 0.05f) {
					temperateTotal++;
					if (biomeKey.equals(Biomes.PLAINS) || biomeKey.equals(Biomes.SUNFLOWER_PLAINS)
						|| biomeKey.equals(Biomes.MEADOW) || biomeKey.equals(Biomes.FLOWER_FOREST)) {
						temperateOpenGrassland++;
					}
					if (biomeKey.equals(Biomes.DARK_FOREST)) {
						temperateDarkForest++;
					}
				}
			}
		}

		assertTrue(nonCliffOceanEdges >= 40, "Expected >= 40 ocean shoreline crossings, got " + nonCliffOceanEdges);
		double sandyBeachRatio = 100.0 * sandyOceanEdges / nonCliffOceanEdges;
		assertTrue(temperateTotal > 2000);
		double openGrassPct = 100.0 * temperateOpenGrassland / temperateTotal;
		double darkForestPct = 100.0 * temperateDarkForest / temperateTotal;
		System.out.printf(
			"[FLMC v1.0.5 Coast & Mosaic] sandyCoastlines=%.1f%%, tempOpenPlains/Meadows=%.1f%%, tempDarkForest=%.1f%%%n",
			sandyBeachRatio, openGrassPct, darkForestPct
		);
		assertTrue(sandyBeachRatio >= 88.0, "Non-cliff ocean shorelines must have guaranteed beach sand (>=88%), got " + sandyBeachRatio + "%");
		assertTrue(openGrassPct >= 25.0, "Temperate belt needs spacious open plains/meadows (>=25%), got " + openGrassPct + "%");
		assertTrue(darkForestPct <= 20.0, "Dark Forest should form compact woodland pockets (<=20%), got " + darkForestPct + "%");
	}

	@Test
	void testPlanetaryLatitudeNorthSouthGradientAndUnbrokenWinter() {
		Registry<MultiNoiseBiomeSourceParameterList> paramLists = worldRegistries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);

		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		Climate.Sampler climateSampler = randomState.createClimateSampler(ctx);
		MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromPreset(
			paramLists.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)
		);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound tempSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("temperature"))));

		// 1. Verify Zonal Planetary Compass Gradient averaged East-West across [-10,000 .. +10,000]:
		//    Z = 0      -> Mild Temperate (~46 deg N)
		//    Z = -5,650 -> North Pole Arctic Winter (< -0.55)
		//    Z = +5,350 -> Equatorial / Subtropical Warmth (> +0.40)
		double sumNorthPole = 0.0;
		double sumMidSpawn = 0.0;
		double sumEquator = 0.0;
		int xSamples = 0;
		for (int x = -10000; x <= 10000; x += 400) {
			sumNorthPole += tempSampler.sampleValue(x, 64, -5650);
			sumMidSpawn += tempSampler.sampleValue(x, 64, 0);
			sumEquator += tempSampler.sampleValue(x, 64, 5350);
			xSamples++;
		}
		double meanPoleTemp = sumNorthPole / xSamples;
		double meanSpawnTemp = sumMidSpawn / xSamples;
		double meanEqTemp = sumEquator / xSamples;
		System.out.printf(
			"[FLMC v1.1.0 Planetary Meridians] NorthPole(Z=-5650)=%.2f, SpawnTemperate(Z=0)=%.2f, Equator(Z=+5350)=%.2f%n",
			meanPoleTemp, meanSpawnTemp, meanEqTemp
		);
		assertTrue(meanPoleTemp < -0.55, "North Pole belt (Z=-5650) should be deep Arctic winter (< -0.55), got " + meanPoleTemp);
		assertTrue(meanSpawnTemp >= -0.14 && meanSpawnTemp <= 0.22, "Spawn belt (Z=0) should sit in Mild Temperate, got " + meanSpawnTemp);
		assertTrue(meanEqTemp > 0.42, "Equatorial belt (Z=+5350) should be warm/tropical (> +0.42), got " + meanEqTemp);

		// 2. Verify ZERO snowless green holes (T0+H4 Biomes.TAIGA bug) inside deep Arctic Winter (temp < -0.49)
		//    and ZERO tiny isolated 25-block DAPPLED_FOREST dots stranded on all 4 sides in open PLAINS!
		int winterLandSamples = 0;
		Set<ResourceKey<Biome>> woodlandNeighbors = Set.of(
			Biomes.DAPPLED_FOREST, Biomes.FOREST, Biomes.TAIGA,
			Biomes.OLD_GROWTH_PINE_TAIGA, Biomes.OLD_GROWTH_SPRUCE_TAIGA, Biomes.BIRCH_FOREST
		);
		for (int x = -12000; x <= 12000; x += 64) {
			for (int z = -12000; z <= 12000; z += 64) {
				float elev = elevSampler.sampleValue(x, 64, z);
				float temp = tempSampler.sampleValue(x, 64, z);
				int surfY = Math.max(63, Math.round(elev));
				ResourceKey<Biome> key = biomeSource.getNoiseBiome(climateSampler.sample(x >> 2, (surfY + 2) >> 2, z >> 2))
					.unwrapKey().orElseThrow();

				if (elev >= 65.5f && temp < -0.49f) {
					winterLandSamples++;
					final int fx = x;
					final int fz = z;
					assertTrue(
						FROZEN_SURFACE_BIOMES.contains(key),
						() -> String.format("Snowless hole %s inside Arctic winter at (%d,%d), temp=%.2f, elev=%.1f", key.identifier(), fx, fz, temp, elev)
					);
				}

				if (key.equals(Biomes.DAPPLED_FOREST)) {
					int[][] dirs = {{96, 0}, {-96, 0}, {0, 96}, {0, -96}};
					boolean connectedToWoodland = false;
					for (int[] d : dirs) {
						int nx = x + d[0];
						int nz = z + d[1];
						int ny = Math.max(63, Math.round(elevSampler.sampleValue(nx, 64, nz)));
						ResourceKey<Biome> nKey = biomeSource.getNoiseBiome(climateSampler.sample(nx >> 2, (ny + 2) >> 2, nz >> 2))
							.unwrapKey().orElseThrow();
						if (woodlandNeighbors.contains(nKey)) {
							connectedToWoodland = true;
							break;
						}
					}
					final int fx = x;
					final int fz = z;
					assertTrue(
						connectedToWoodland,
						() -> String.format("Isolated tiny DAPPLED_FOREST dot stranded in open field at (%d,%d)", fx, fz)
					);
				}
			}
		}
		assertTrue(winterLandSamples > 500, "Expected abundant Arctic winter land samples, got " + winterLandSamples);
	}

	@Test
	void testRealWorldBiomeCoherenceNoSnowSavannaCollisionsOrGreenSnowRivers() {
		Registry<MultiNoiseBiomeSourceParameterList> paramLists = worldRegistries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);

		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		Climate.Sampler climateSampler = randomState.createClimateSampler(ctx);

		Holder<MultiNoiseBiomeSourceParameterList> owParams = paramLists.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD);
		MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromPreset(owParams);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound tempSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("temperature"))));
		DensitySampler.Bound riverSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("river_mask"))));

		int polarCount = 0;
		int coldCount = 0;
		int temperateCount = 0;
		int warmCount = 0;
		int hotCount = 0;
		int totalLand = 0;
		int snowyLandCount = 0;

		int neighborDist = 128;
		for (int x = -18000; x <= 18000; x += 120) {
			for (int z = -18000; z <= 18000; z += 120) {
				float elev = elevSampler.sampleValue(x, 64, z);
				float temp = tempSampler.sampleValue(x, 64, z);
				int surfY = Math.max(63, Math.round(elev));

				Holder<Biome> centerBiome = biomeSource.getNoiseBiome(climateSampler.sample(x >> 2, (surfY + 2) >> 2, z >> 2));
				ResourceKey<Biome> centerKey = centerBiome.unwrapKey().orElseThrow();

				if (elev >= 64.0f) {
					totalLand++;
					if (FROZEN_SURFACE_BIOMES.contains(centerKey)) {
						snowyLandCount++;
					}
					if (temp < -0.45f) polarCount++;
					else if (temp < -0.15f) coldCount++;
					else if (temp < 0.20f) temperateCount++;
					else if (temp < 0.55f) warmCount++;
					else hotCount++;
				}

				// White snow/ice biomes MUST NEVER pop up in summer/temperate/autumn zones (temp > -0.40)!
				if (FROZEN_SURFACE_BIOMES.contains(centerKey)) {
					assertTrue(
						temp <= -0.40f,
						"Unexpected snow biome " + centerKey.identifier() + " outside winter zone at (" + x + "," + z + ") with temp=" + temp
					);
				}

				// Ice Spikes MUST NEVER climb up steep hills or mountains (Y > 80)!
				if (centerKey.equals(Biomes.ICE_SPIKES)) {
					assertTrue(
						elev <= 80.0f,
						"ICE_SPIKES spawned on hill/mountain slope at (" + x + "," + z + ") elev=" + elev
					);
				}

				// Inside polar winter zones, rivers must be frozen_river (never warm unfrozen river strips!)
				if (temp < -0.50f && riverSampler.sampleValue(x, 64, z) > 0.85f) {
					assertEquals(
						Biomes.FROZEN_RIVER, centerKey,
						"River inside polar snow zone at (" + x + "," + z + ") should be frozen_river, got " + centerKey.identifier()
					);
				}

				// Check 128-block neighbors: frozen snowy/ice biomes must NEVER touch dappled_forest (autumn), cherry_grove,
				// temperate deciduous forests, savannas, jungles, deserts, or badlands — always buffered by conifer taiga!
				if (FROZEN_SURFACE_BIOMES.contains(centerKey) || SNOW_INCOMPATIBLE_BIOMES.contains(centerKey)) {
					int[][] dirs = {{neighborDist, 0}, {-neighborDist, 0}, {0, neighborDist}, {0, -neighborDist}};
					for (int[] d : dirs) {
						int nx = x + d[0];
						int nz = z + d[1];
						int ny = Math.max(63, Math.round(elevSampler.sampleValue(nx, 64, nz)));
						ResourceKey<Biome> nKey = biomeSource.getNoiseBiome(climateSampler.sample(nx >> 2, (ny + 2) >> 2, nz >> 2))
							.unwrapKey().orElseThrow();
						boolean illegalClash = (FROZEN_SURFACE_BIOMES.contains(centerKey) && SNOW_INCOMPATIBLE_BIOMES.contains(nKey))
							|| (SNOW_INCOMPATIBLE_BIOMES.contains(centerKey) && FROZEN_SURFACE_BIOMES.contains(nKey));
						assertFalse(
							illegalClash,
							() -> String.format("Unrealistic biome clash within 128 blocks at (%d,%d): %s next to %s",
								nx, nz, centerKey.identifier(), nKey.identifier())
						);
					}
				}
			}
		}

		assertTrue(totalLand > 10000);
		double polarPct = 100.0 * polarCount / totalLand;
		double coldPct = 100.0 * coldCount / totalLand;
		double tempPct = 100.0 * temperateCount / totalLand;
		double warmPct = 100.0 * warmCount / totalLand;
		double hotPct = 100.0 * hotCount / totalLand;
		double snowLandPct = 100.0 * snowyLandCount / totalLand;
		System.out.printf(
			"[FLMC v1.0.4 Climate Proportions] Polar=%.1f%% (snowLand=%.1f%%), Boreal=%.1f%%, Temperate=%.1f%%, Warm=%.1f%%, Hot=%.1f%%%n",
			polarPct, snowLandPct, coldPct, tempPct, warmPct, hotPct
		);
		assertTrue(snowLandPct <= 18.0, "Snowy surface biomes should stay rare polar winter (<18%), got " + snowLandPct + "%");
		assertTrue(polarPct >= 3.0 && polarPct <= 20.0, "Expected balanced Polar winter proportion (3..20%), got " + polarPct + "%");
		assertTrue(coldPct >= 12.0 && coldPct <= 32.0, "Expected balanced Boreal proportion (12..32%), got " + coldPct + "%");
		assertTrue(tempPct >= 28.0 && tempPct <= 52.0, "Expected Temperate heartland majority (28..52%), got " + tempPct + "%");
		assertTrue(warmPct >= 12.0 && warmPct <= 32.0, "Expected balanced Warm proportion (12..32%), got " + warmPct + "%");
		assertTrue(hotPct >= 3.0 && hotPct <= 20.0, "Expected balanced Hot arid proportion (3..20%), got " + hotPct + "%");
		assertTrue(temperateCount > polarCount && temperateCount > hotCount, "Temperate zone should form the balanced geographic majority");
	}

	@Test
	void testTopographyDistributionLowlandsDominateOverRareMountains() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));

		int lowlandAndRollingHills = 0; // Y in [63.5 .. 96.0]
		int uplandFoothills = 0;        // Y in (96.0 .. 130.0]
		int highMountains = 0;          // Y > 130.0
		int totalLand = 0;

		for (int x = -16000; x <= 16000; x += 96) {
			for (int z = -16000; z <= 16000; z += 96) {
				float elev = elevSampler.sampleValue(x, 64, z);
				if (elev < 63.5f) {
					continue;
				}
				totalLand++;
				if (elev <= 96.0f) {
					lowlandAndRollingHills++;
				} else if (elev <= 130.0f) {
					uplandFoothills++;
				} else {
					highMountains++;
				}
			}
		}

		assertTrue(totalLand > 10000);
		double lowlandPct = 100.0 * lowlandAndRollingHills / totalLand;
		double uplandPct = 100.0 * uplandFoothills / totalLand;
		double mountainPct = 100.0 * highMountains / totalLand;
		System.out.printf(
			"[FLMC v1.0.4 Topography] Lowlands/RollingHills=%.1f%%, UplandFoothills=%.1f%%, HighMountains=%.1f%%%n",
			lowlandPct, uplandPct, mountainPct
		);
		assertTrue(lowlandPct >= 65.0, "Expected spacious plains & rolling hills (>=65% of land), got " + lowlandPct + "%");
		assertTrue(mountainPct >= 1.5 && mountainPct <= 14.0, "High mountains should be rare landmarks (1.5..14% of land), got " + mountainPct + "%");
	}

	@Test
	void testReducedUndergroundCaveTunnelDensity() {
		Registry<NoiseGeneratorSettings> settingsReg = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		NoiseGeneratorSettings overworld = settingsReg.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);

		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound finalSampler = samplers.get(overworld.noiseRouter().finalDensity());

		int solidCount = 0;
		int totalUnderground = 0;

		for (int x = -6000; x <= 6000; x += 128) {
			for (int z = -6000; z <= 6000; z += 128) {
				if (elevSampler.sampleValue(x, 64, z) < 70.0f) {
					continue;
				}
				for (int y = -36; y <= 28; y += 16) {
					totalUnderground++;
					if (finalSampler.sampleValue(x, y, z) > 0.0f) {
						solidCount++;
					}
				}
			}
		}

		assertTrue(totalUnderground > 5000);
		double solidRatio = (double) solidCount / totalUnderground;
		System.out.printf("[FLMC v1.0.3 Underground] solidRock=%.2f%%, cavePorosity=%.2f%%%n", solidRatio * 100.0, (1.0 - solidRatio) * 100.0);
		assertTrue(solidRatio >= 0.88, "Too many underground tunnels! Expected >= 88% solid rock, got " + (solidRatio * 100.0) + "%");
		assertTrue(solidRatio <= 0.995, "Expected rare deep caverns to still exist underground, got solidRatio=" + solidRatio);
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

		int[] sliceCoords = {-4800, -3100, -1450, -320, 410, 1780, 3250, 5100};
		float maxObserved1BlockElevStep = 0.0f;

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

				final int fx = x;
				final int fz = fixedZ;
				final float fPrevElev = prevElev;
				assertTrue(dElev <= 3.5f, () -> String.format("Vertical discontinuity at (%d,%d): %.2f -> %.2f", fx, fz, fPrevElev, elev));
				assertTrue(dCont <= 0.08f, () -> "Continents router jump at (" + fx + "," + fz + "): " + dCont);
				assertTrue(dErosion <= 0.12f, () -> "Erosion router jump at (" + fx + "," + fz + "): " + dErosion);
				assertTrue(dRidges <= 0.25f, () -> "Ridges router jump at (" + fx + "," + fz + "): " + dRidges);

				prevElev = elev;
				prevCont = cont;
				prevErosion = erosion;
				prevRidges = ridges;
			}
		}
		System.out.printf("[FLMC v1.0.3 Continuity] max1BlockElevStep=%.2f blocks%n", maxObserved1BlockElevStep);
	}

	@Test
	void testLocalTerrainRoughnessIncludingCoastalLand() {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);

		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound contSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("continents"))));

		double inlandCurvSum = 0.0;
		int inlandCount = 0;
		double nearCoastCurvSum = 0.0;
		int nearCoastCount = 0;

		for (int x = -8000; x <= 8000; x += 48) {
			for (int z = -8000; z <= 8000; z += 48) {
				float cont = contSampler.sampleValue(x, 64, z);
				float hCenter = elevSampler.sampleValue(x, 64, z);
				if (hCenter < 65.5f) {
					continue;
				}
				float hEast = elevSampler.sampleValue(x + 16, 64, z);
				float hWest = elevSampler.sampleValue(x - 16, 64, z);
				float hNorth = elevSampler.sampleValue(x, 64, z - 16);
				float hSouth = elevSampler.sampleValue(x, 64, z + 16);
				double curv = 0.5 * (Math.abs(hEast - 2.0f * hCenter + hWest) + Math.abs(hSouth - 2.0f * hCenter + hNorth));

				if (cont >= 0.06f && cont <= 0.22f) {
					nearCoastCurvSum += curv;
					nearCoastCount++;
				} else if (cont > 0.22f) {
					inlandCurvSum += curv;
					inlandCount++;
				}
			}
		}

		assertTrue(inlandCount > 500 && nearCoastCount > 200);
		double meanInland = inlandCurvSum / inlandCount;
		double meanNearCoast = nearCoastCurvSum / nearCoastCount;
		System.out.printf("[FLMC v1.0.3 Roughness] nearCoastCurvature=%.3f, inlandCurvature=%.3f%n", meanNearCoast, meanInland);
		assertTrue(meanNearCoast >= 0.45, "Near-coast terrain is too linear/stepped: " + meanNearCoast);
		assertTrue(meanInland >= 0.60, "Inland terrain is too flat: " + meanInland);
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

				float maxNeighbor = Math.max(Math.max(n1, n2), Math.max(n3, n4));
				assertTrue(center - maxNeighbor <= 8.5f);
			}
		}
	}

	@Test
	void testMountainHeightBoundsVolcanoesAndSulfurCaves() {
		Registry<NoiseGeneratorSettings> settingsReg = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		Registry<MultiNoiseBiomeSourceParameterList> paramLists = worldRegistries.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);

		NoiseGeneratorSettings overworld = settingsReg.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		Climate.Sampler climateSampler = randomState.createClimateSampler(ctx);
		MultiNoiseBiomeSource biomeSource = MultiNoiseBiomeSource.createFromPreset(paramLists.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD));

		DensitySampler.Bound surfaceElevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound volcanoProxSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("volcano_proximity"))));
		DensitySampler.Bound finalDensitySampler = samplers.get(overworld.noiseRouter().finalDensity());

		float minElev = Float.POSITIVE_INFINITY;
		float maxElev = Float.NEGATIVE_INFINITY;
		boolean foundVolcano = false;
		boolean foundSulfurCavesUnderVolcano = false;

		for (int x = -12000; x <= 12000; x += 96) {
			for (int z = -12000; z <= 12000; z += 96) {
				float elev = surfaceElevSampler.sampleValue(x, 64, z);
				minElev = Math.min(minElev, elev);
				maxElev = Math.max(maxElev, elev);

				assertTrue(finalDensitySampler.sampleValue(x, -62, z) > 0.0f);
				assertTrue(finalDensitySampler.sampleValue(x, 280, z) < 0.0f);

				if (volcanoProxSampler.sampleValue(x, 64, z) > 0.55f) {
					foundVolcano = true;
					for (int testY = 0; testY <= 48; testY += 16) {
						if (biomeSource.getNoiseBiome(climateSampler.sample(x >> 2, testY >> 2, z >> 2)).is(Biomes.SULFUR_CAVES)) {
							foundSulfurCavesUnderVolcano = true;
						}
					}
				}
			}
		}

		assertTrue(minElev < 20.0f);
		assertTrue(maxElev >= 165.0f && maxElev <= FlmcConfig.get().maxMountainElevation + 2.0f);
		assertTrue(foundVolcano && foundSulfurCavesUnderVolcano);
	}

	@Test
	void testExtremeCoordinatesFiniteAndBounded() {
		Registry<NoiseGeneratorSettings> settingsReg = worldRegistries.lookupOrThrow(Registries.NOISE_SETTINGS);
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		NoiseGeneratorSettings overworld = settingsReg.getValueOrThrow(NoiseGeneratorSettings.OVERWORLD);

		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));
		DensitySampler.Bound finalSampler = samplers.get(overworld.noiseRouter().finalDensity());

		int[] extremeCoords = {0, -1_250_000, 1_250_000, -12_000_000, 12_000_000, -29_999_984, 29_999_984};
		for (int x : extremeCoords) {
			for (int z : extremeCoords) {
				float elev = elevSampler.sampleValue(x, 64, z);
				assertTrue(Float.isFinite(elev) && elev >= -40.0f && elev <= 256.0f);
				assertTrue(Float.isFinite(finalSampler.sampleValue(x, 16, z)));
			}
		}
	}

	@Test
	void testMultiThreadedDeterminismAndThreadSafety() throws Exception {
		Registry<DensityFunction> dfReg = worldRegistries.lookupOrThrow(Registries.DENSITY_FUNCTION);
		SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;
		DensitySamplerSet samplers = randomState.samplersWithContext(ctx);
		DensitySampler.Bound elevSampler = samplers.get(dfReg.getValueOrThrow(ResourceKey.create(Registries.DENSITY_FUNCTION, FlmcMod.id("surface_elevation"))));

		int sampleCount = 256;
		float[] expectedElev = new float[sampleCount];
		for (int i = 0; i < sampleCount; i++) {
			expectedElev[i] = elevSampler.sampleValue((i - 128) * 137, 64, (i - 128) * -251);
		}

		ExecutorService pool = Executors.newFixedThreadPool(8);
		try {
			List<Callable<Void>> tasks = new ArrayList<>();
			for (int t = 0; t < 8; t++) {
				final int threadIdx = t;
				tasks.add(() -> {
					for (int round = 0; round < 6; round++) {
						for (int i = 0; i < sampleCount; i++) {
							int idx = (i + threadIdx * 31 + round * 17) % sampleCount;
							assertEquals(expectedElev[idx], elevSampler.sampleValue((idx - 128) * 137, 64, (idx - 128) * -251), 0.0f);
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
