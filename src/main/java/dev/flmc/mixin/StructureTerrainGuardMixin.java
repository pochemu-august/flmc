package dev.flmc.mixin;

import dev.flmc.config.FlmcConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Dense 2D grid terrain validator for Overworld surface land structures (villages, pillager outposts,
 * temples, mansions, camps). Checks a full 9x9 grid (7-block spacing across 56x56 blocks) for both total
 * relief and adjacent local step steepness so narrow gullies, cliff edges, or gorges cannot slip between probes.
 */
@Mixin(Structure.class)
public abstract class StructureTerrainGuardMixin {
	@Unique
	private static final int GRID_HALF_STEPS_LARGE = 4;
	@Unique
	private static final int GRID_HALF_STEPS_SMALL = 2;
	@Unique
	private static final int GRID_STEP_BLOCKS = 7;

	@Shadow
	public abstract GenerationStep.Decoration step();

	@Shadow
	public abstract TerrainAdjustment terrainAdaptation();

	@Inject(method = "findValidGenerationPoint", at = @At("RETURN"), cancellable = true)
	private void flmc$filterSteepOrHighSurfaceStructures(
		Structure.GenerationContext context,
		CallbackInfoReturnable<Optional<Structure.GenerationStub>> cir
	) {
		Optional<Structure.GenerationStub> stubOpt = cir.getReturnValue();
		if (stubOpt.isEmpty()) {
			return;
		}

		FlmcConfig cfg = FlmcConfig.get();
		if (!cfg.restrictStructuresToFlatTerrain) {
			return;
		}

		if (this.step() != GenerationStep.Decoration.SURFACE_STRUCTURES) {
			return;
		}

		ChunkGenerator gen = context.chunkGenerator();
		if (!(gen instanceof NoiseBasedChunkGenerator noiseGen) || !noiseGen.stable(NoiseGeneratorSettings.OVERWORLD)) {
			return;
		}

		TerrainAdjustment adjustment = this.terrainAdaptation();
		if (adjustment == TerrainAdjustment.BURY) {
			return;
		}

		BlockPos pos = stubOpt.get().position();
		int cx = pos.getX();
		int cz = pos.getZ();
		int seaLevel = gen.getSeaLevel();
		LevelHeightAccessor heightAcc = context.heightAccessor();
		RandomState randState = context.randomState();

		int centerFloorY = gen.getFirstOccupiedHeight(cx, cz, Heightmap.Types.OCEAN_FLOOR_WG, heightAcc, randState);

		boolean isBeardedTownOrOutpost = (adjustment == TerrainAdjustment.BEARD_THIN
			|| adjustment == TerrainAdjustment.BEARD_BOX
			|| adjustment == TerrainAdjustment.ENCAPSULATE);

		if (!isBeardedTownOrOutpost) {
			// Leave underwater shipwrecks/monuments/ocean ruins and low marsh swamp huts untouched
			if (centerFloorY <= seaLevel + 2) {
				return;
			}
			if (centerFloorY > cfg.maxStructureElevation) {
				cir.setReturnValue(Optional.empty());
				return;
			}
			if (!flmc$isDenseGridGentle(
				gen, heightAcc, randState, cx, cz,
				GRID_HALF_STEPS_SMALL, cfg.maxStructureOuterSlopeDelta - 2, cfg.maxStructureAdjacentStepDelta + 1,
				seaLevel, cfg.maxStructureElevation
			)) {
				cir.setReturnValue(Optional.empty());
			}
			return;
		}

		if (centerFloorY < seaLevel || centerFloorY > cfg.maxStructureElevation) {
			cir.setReturnValue(Optional.empty());
			return;
		}

		if (!flmc$isDenseGridGentle(
			gen, heightAcc, randState, cx, cz,
			GRID_HALF_STEPS_LARGE, cfg.maxStructureOuterSlopeDelta, cfg.maxStructureAdjacentStepDelta,
			seaLevel, cfg.maxStructureElevation
		)) {
			cir.setReturnValue(Optional.empty());
		}
	}

	@Unique
	private static boolean flmc$isDenseGridGentle(
		ChunkGenerator gen,
		LevelHeightAccessor heightAcc,
		RandomState randState,
		int cx,
		int cz,
		int halfSteps,
		int maxTotalDelta,
		int maxAdjacentStep,
		int minAllowedFloorY,
		int maxAllowedFloorY
	) {
		int size = halfSteps * 2 + 1;
		int[][] heights = new int[size][size];
		int minY = Integer.MAX_VALUE;
		int maxY = Integer.MIN_VALUE;

		for (int gx = -halfSteps; gx <= halfSteps; gx++) {
			int ix = gx + halfSteps;
			int wx = cx + gx * GRID_STEP_BLOCKS;
			for (int gz = -halfSteps; gz <= halfSteps; gz++) {
				int iz = gz + halfSteps;
				int wz = cz + gz * GRID_STEP_BLOCKS;
				int y = gen.getFirstOccupiedHeight(wx, wz, Heightmap.Types.OCEAN_FLOOR_WG, heightAcc, randState);
				if (y < minAllowedFloorY || y > maxAllowedFloorY) {
					return false;
				}
				heights[ix][iz] = y;
				minY = Math.min(minY, y);
				maxY = Math.max(maxY, y);
				if (maxY - minY > maxTotalDelta) {
					return false;
				}
				if (ix > 0 && Math.abs(y - heights[ix - 1][iz]) > maxAdjacentStep) {
					return false;
				}
				if (iz > 0 && Math.abs(y - heights[ix][iz - 1]) > maxAdjacentStep) {
					return false;
				}
			}
		}
		return true;
	}
}
