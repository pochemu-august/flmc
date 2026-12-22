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
 * Prevents Overworld surface land structures (villages, pillager outposts, temples, mansions, camps)
 * from generating on steep mountain flanks, cliff edges, gorges, or high-altitude peaks where half of the
 * structure would hang in mid-air or cut into solid rock walls.
 */
@Mixin(Structure.class)
public abstract class StructureTerrainGuardMixin {
	@Unique
	private static final int INNER_CHECK_RADIUS = 14;
	@Unique
	private static final int OUTER_CHECK_RADIUS = 28;
	@Unique
	private static final int[][] RING_DIRECTIONS = {
		{1, 0}, {-1, 0}, {0, 1}, {0, -1},
		{1, 1}, {1, -1}, {-1, 1}, {-1, -1}
	};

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
			if (!flmc$isFootprintGentle(gen, heightAcc, randState, cx, cz, centerFloorY, INNER_CHECK_RADIUS, cfg.maxStructureInnerSlopeDelta + 2, seaLevel)) {
				cir.setReturnValue(Optional.empty());
			}
			return;
		}

		// Bearded surface structures (villages, pillager outposts, camps): enforce low elevation and gentle 56x56 relief
		if (centerFloorY < seaLevel || centerFloorY > cfg.maxStructureElevation) {
			cir.setReturnValue(Optional.empty());
			return;
		}

		if (!flmc$isFootprintGentle(gen, heightAcc, randState, cx, cz, centerFloorY, INNER_CHECK_RADIUS, cfg.maxStructureInnerSlopeDelta, seaLevel - 1)
			|| !flmc$isFootprintGentle(gen, heightAcc, randState, cx, cz, centerFloorY, OUTER_CHECK_RADIUS, cfg.maxStructureOuterSlopeDelta, seaLevel - 1)) {
			cir.setReturnValue(Optional.empty());
		}
	}

	@Unique
	private static boolean flmc$isFootprintGentle(
		ChunkGenerator gen,
		LevelHeightAccessor heightAcc,
		RandomState randState,
		int cx,
		int cz,
		int centerY,
		int radius,
		int maxAllowedDelta,
		int minAllowedFloorY
	) {
		int minY = centerY;
		int maxY = centerY;
		for (int[] dir : RING_DIRECTIONS) {
			int sx = cx + dir[0] * radius;
			int sz = cz + dir[1] * radius;
			int y = gen.getFirstOccupiedHeight(sx, sz, Heightmap.Types.OCEAN_FLOOR_WG, heightAcc, randState);
			if (y < minAllowedFloorY) {
				return false;
			}
			minY = Math.min(minY, y);
			maxY = Math.max(maxY, y);
			if (maxY - minY > maxAllowedDelta) {
				return false;
			}
		}
		return true;
	}
}
