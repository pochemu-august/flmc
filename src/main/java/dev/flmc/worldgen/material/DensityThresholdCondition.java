package dev.flmc.worldgen.material;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.MaterialRules;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;

/**
 * Material condition testing whether a {@link DensityFunction} evaluates within {@code [minThreshold, maxThreshold]}.
 */
public record DensityThresholdCondition(
	DensityFunction density,
	float minThreshold,
	float maxThreshold
) implements MaterialCondition {
	private static final int Y_AXIS_MASK = 2;

	public static final MapCodec<DensityThresholdCondition> CODEC = RecordCodecBuilder.mapCodec(instance ->
		instance.group(
			DensityFunction.CODEC.fieldOf("density").forGetter(DensityThresholdCondition::density),
			DensityFunctions.NOISE_VALUE_CODEC.optionalFieldOf("min_threshold", -Float.MAX_VALUE).forGetter(DensityThresholdCondition::minThreshold),
			DensityFunctions.NOISE_VALUE_CODEC.optionalFieldOf("max_threshold", Float.MAX_VALUE).forGetter(DensityThresholdCondition::maxThreshold)
		).apply(instance, DensityThresholdCondition::new)
	);

	@Override
	public ConditionEvaluator compile(MaterialRuleContext context) {
		boolean onlyXZ = (this.density.domainAxes() & Y_AXIS_MASK) == 0;
		MaterialRules.DensityGetter getter = context.getDensitiesInChunk(this.density, !onlyXZ);
		if (onlyXZ) {
			return new MaterialRuleContext.LazyXZCondition(context) {
				@Override
				protected boolean compute() {
					float v = getter.get();
					return v >= minThreshold && v <= maxThreshold;
				}
			};
		}
		return () -> {
			float v = getter.get();
			return v >= minThreshold && v <= maxThreshold;
		};
	}

	@Override
	public MapCodec<? extends MaterialCondition> codec() {
		return CODEC;
	}
}
