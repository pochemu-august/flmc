package dev.flmc;

import dev.flmc.config.FlmcConfig;
import dev.flmc.worldgen.density.TectonicFieldFunction;
import dev.flmc.worldgen.feature.SulfurHotSpringFeature;
import dev.flmc.worldgen.material.DensityThresholdCondition;
import dev.flmc.worldgen.material.SlopeCondition;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.biome.v1.BiomeModifications;
import net.fabricmc.fabric.api.biome.v1.BiomeSelectors;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Main Fabric initializer for FLMC: Tectonic Overworld (Minecraft 26.4.1).
 * Registers custom tectonic density functions, material conditions, and geothermal features.
 */
public class FlmcMod implements ModInitializer {
	public static final String MOD_ID = "flmc";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static final ResourceKey<PlacedFeature> SULFUR_HOT_SPRING_PLACED = ResourceKey.create(
		Registries.PLACED_FEATURE,
		id("sulfur_hot_spring")
	);

	/**
	 * Creates a namespaced {@link Identifier} under {@value #MOD_ID}.
	 */
	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	@Override
	public void onInitialize() {
		FlmcConfig.load();

		Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, id("tectonic_field"), TectonicFieldFunction.CODEC);
		Registry.register(BuiltInRegistries.MATERIAL_CONDITION_TYPE, id("slope"), SlopeCondition.CODEC);
		Registry.register(BuiltInRegistries.MATERIAL_CONDITION_TYPE, id("density_threshold"), DensityThresholdCondition.CODEC);
		Registry.register(BuiltInRegistries.FEATURE_TYPE, id("sulfur_hot_spring"), SulfurHotSpringFeature.CODEC);

		BiomeModifications.addFeature(
			BiomeSelectors.foundInOverworld(),
			GenerationStep.Decoration.LAKES,
			SULFUR_HOT_SPRING_PLACED
		);

		LOGGER.info("FLMC: Tectonic Overworld initialized for Minecraft 26.4.1");
	}
}
