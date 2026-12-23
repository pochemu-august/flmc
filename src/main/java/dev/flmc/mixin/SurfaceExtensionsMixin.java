package dev.flmc.mixin;

import dev.flmc.config.FlmcConfig;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.SurfaceExtensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Suppresses vanilla's hardcoded 2-4 block wide vertical terracotta needle pillars in {@code minecraft:eroded_badlands}
 * so badlands skylines use FLMC's natural multi-tiered mesas and canyon slopes instead of thin horizon spikes.
 */
@SuppressWarnings("deprecation")
@Mixin(SurfaceExtensions.class)
public abstract class SurfaceExtensionsMixin {
	@Inject(method = "extendErodedBadlands", at = @At("HEAD"), cancellable = true)
	private void flmc$disableThinBadlandsPillars(NoiseColumn column, int blockX, int blockZ, CallbackInfo ci) {
		if (FlmcConfig.get().disableVanillaBadlandsPillars) {
			ci.cancel();
		}
	}
}
