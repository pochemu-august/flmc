package dev.flmc.worldgen.material;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.condition.ConditionEvaluator;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;

/**
 * Isotropic 2D Euclidean surface-gradient material condition ({@code sqrt(gx^2 + gz^2) >= minSlope}).
 * Eliminates directional staircase grass artifacts on diagonal cliff walls.
 */
public record SlopeCondition(float minSlope) implements MaterialCondition {
	public static final MapCodec<SlopeCondition> CODEC = RecordCodecBuilder.mapCodec(instance ->
		instance.group(
			Codec.floatRange(0.5f, 32.0f).fieldOf("min_slope").forGetter(SlopeCondition::minSlope)
		).apply(instance, SlopeCondition::new)
	);

	@Override
	public ConditionEvaluator compile(MaterialRuleContext context) {
		float minSlopeSq = this.minSlope * this.minSlope;
		return new MaterialRuleContext.LazyXZCondition(context) {
			@Override
			protected boolean compute() {
				long gx = this.context.surfaceGradientX();
				long gz = this.context.surfaceGradientZ();
				return (float) (gx * gx + gz * gz) >= minSlopeSq;
			}
		};
	}

	@Override
	public MapCodec<? extends MaterialCondition> codec() {
		return CODEC;
	}
}
