package dev.flmc.worldgen.feature;

import com.mojang.serialization.MapCodec;
import dev.flmc.config.FlmcConfig;
import dev.flmc.worldgen.density.VolcanoGrid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PotentSulfurBlock;
import net.minecraft.world.level.block.SpeleothemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.PotentSulfurState;
import net.minecraft.world.level.block.state.properties.SpeleothemThickness;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.Feature;

/**
 * Generates surface geothermal sulfur hot springs and bubbling geyser pools on flat terraces
 * around stratovolcano flanks.
 */
public final class SulfurHotSpringFeature implements Feature {
	public static final SulfurHotSpringFeature INSTANCE = new SulfurHotSpringFeature();
	public static final MapCodec<SulfurHotSpringFeature> CODEC = MapCodec.unit(INSTANCE);

	private static final Identifier VOLCANO_CELLS_ID = Identifier.fromNamespaceAndPath("flmc", "volcano_cells");
	private static final float MIN_VOLCANO_PROXIMITY = 0.14f;
	private static final float MAX_VOLCANO_PROXIMITY = 0.72f;
	private static final int MIN_SPRING_Y = 64;
	private static final int MAX_SPRING_Y = 148;
	private static final int MAX_TERRACE_RELIEF = 2;

	private SulfurHotSpringFeature() {
	}

	@Override
	public MapCodec<? extends Feature> codec() {
		return CODEC;
	}

	@Override
	public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
		FlmcConfig cfg = FlmcConfig.get();
		if (!cfg.enableVolcanoes || !cfg.enableSulfurHotSprings) {
			return false;
		}

		PositionalRandomFactory rootFactory = WorldgenRandom.Algorithm.XOROSHIRO.newInstance(level.getSeed()).forkPositional();
		long volcanoSeed = rootFactory.fromHashOf(VOLCANO_CELLS_ID).nextLong();

		float prox = VolcanoGrid.estimateProximity(origin.getX(), origin.getZ(), volcanoSeed, cfg.volcanoFrequency);
		if (prox < MIN_VOLCANO_PROXIMITY || prox > MAX_VOLCANO_PROXIMITY) {
			return false;
		}

		int surfaceY = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, origin.getX(), origin.getZ()) - 1;
		if (surfaceY < MIN_SPRING_Y || surfaceY > MAX_SPRING_Y) {
			return false;
		}

		int minRimY = surfaceY;
		int maxRimY = surfaceY;
		for (int dx = -4; dx <= 4; dx += 2) {
			for (int dz = -4; dz <= 4; dz += 2) {
				int hy = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, origin.getX() + dx, origin.getZ() + dz) - 1;
				minRimY = Math.min(minRimY, hy);
				maxRimY = Math.max(maxRimY, hy);
			}
		}
		if (maxRimY - minRimY > MAX_TERRACE_RELIEF) {
			return false;
		}

		int poolY = minRimY;
		BlockPos center = new BlockPos(origin.getX(), poolY, origin.getZ());
		BlockState ground = level.getBlockState(center);
		if (ground.isAir() || !ground.getFluidState().isEmpty() || ground.is(BlockTags.FEATURES_CANNOT_REPLACE)) {
			return false;
		}

		float radiusX = 2.6f + random.nextFloat() * 1.4f;
		float radiusZ = 2.6f + random.nextFloat() * 1.4f;
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

		for (int dx = -5; dx <= 5; dx++) {
			for (int dz = -5; dz <= 5; dz++) {
				float nx = dx / radiusX;
				float nz = dz / radiusZ;
				float dist = (float) Math.sqrt(nx * nx + nz * nz) + (random.nextFloat() - 0.5f) * 0.16f;
				if (dist > 1.42f) {
					continue;
				}

				int wx = center.getX() + dx;
				int wz = center.getZ() + dz;

				if (dist <= 0.92f) {
					for (int ay = 1; ay <= 3; ay++) {
						pos.set(wx, poolY + ay, wz);
						if (!level.getBlockState(pos).is(BlockTags.FEATURES_CANNOT_REPLACE)) {
							this.setBlock(level, pos, Blocks.AIR.defaultBlockState());
						}
					}

					pos.set(wx, poolY - 1, wz);
					if (!level.getBlockState(pos).is(BlockTags.FEATURES_CANNOT_REPLACE)) {
						this.setBlock(level, pos, pickGeothermalFloor(random, dist));
					}
					pos.set(wx, poolY - 2, wz);
					if (!level.getBlockState(pos).is(BlockTags.FEATURES_CANNOT_REPLACE)) {
						this.setBlock(level, pos, Blocks.TUFF.defaultBlockState());
					}

					pos.set(wx, poolY, wz);
					this.setBlock(level, pos, Blocks.WATER.defaultBlockState());
				} else {
					for (int ay = 1; ay <= 2; ay++) {
						pos.set(wx, poolY + ay, wz);
						BlockState above = level.getBlockState(pos);
						if (!above.isAir() && !above.is(BlockTags.FEATURES_CANNOT_REPLACE) && !above.is(BlockTags.LOGS)) {
							this.setBlock(level, pos, Blocks.AIR.defaultBlockState());
						}
					}

					BlockState rimBlock = pickGeothermalRim(random, dist);
					pos.set(wx, poolY, wz);
					if (!level.getBlockState(pos).is(BlockTags.FEATURES_CANNOT_REPLACE)) {
						this.setBlock(level, pos, rimBlock);
					}
					pos.set(wx, poolY - 1, wz);
					if (!level.getBlockState(pos).is(BlockTags.FEATURES_CANNOT_REPLACE)) {
						this.setBlock(level, pos, Blocks.TUFF.defaultBlockState());
					}

					if (rimBlock.is(Blocks.SULFUR) && random.nextFloat() < 0.24f) {
						pos.set(wx, poolY + 1, wz);
						if (level.getBlockState(pos).isAir()) {
							BlockState spike = Blocks.SULFUR_SPIKE.defaultBlockState()
								.setValue(SpeleothemBlock.TIP_DIRECTION, Direction.UP)
								.setValue(SpeleothemBlock.THICKNESS, SpeleothemThickness.TIP)
								.setValue(SpeleothemBlock.WATERLOGGED, false);
							this.setBlock(level, pos, spike);
						}
					}
				}
			}
		}

		BlockPos magmaPos = center.below(2);
		BlockPos potentPos = center.below(1);
		this.setBlock(level, magmaPos, Blocks.MAGMA_BLOCK.defaultBlockState());
		BlockState potent = Blocks.POTENT_SULFUR.defaultBlockState()
			.setValue(PotentSulfurBlock.STATE, random.nextBoolean() ? PotentSulfurState.DORMANT : PotentSulfurState.WET);
		this.setBlock(level, potentPos, potent);
		this.setBlock(level, center, Blocks.WATER.defaultBlockState());
		level.scheduleTick(potentPos, Blocks.POTENT_SULFUR, 2);

		return true;
	}

	private static BlockState pickGeothermalFloor(RandomSource random, float dist) {
		float r = random.nextFloat();
		if (dist < 0.42f && r < 0.35f) {
			return Blocks.MAGMA_BLOCK.defaultBlockState();
		}
		if (r < 0.52f) {
			return Blocks.SULFUR.defaultBlockState();
		}
		if (r < 0.72f) {
			return Blocks.CALCITE.defaultBlockState();
		}
		if (r < 0.86f) {
			return Blocks.CINNABAR.defaultBlockState();
		}
		return Blocks.SMOOTH_BASALT.defaultBlockState();
	}

	private static BlockState pickGeothermalRim(RandomSource random, float dist) {
		float r = random.nextFloat();
		if (dist < 1.15f) {
			if (r < 0.48f) {
				return Blocks.SULFUR.defaultBlockState();
			}
			if (r < 0.76f) {
				return Blocks.CALCITE.defaultBlockState();
			}
			if (r < 0.90f) {
				return Blocks.CINNABAR.defaultBlockState();
			}
			return Blocks.TUFF.defaultBlockState();
		}
		if (r < 0.45f) {
			return Blocks.CALCITE.defaultBlockState();
		}
		if (r < 0.75f) {
			return Blocks.TUFF.defaultBlockState();
		}
		if (r < 0.90f) {
			return Blocks.SULFUR.defaultBlockState();
		}
		return Blocks.SMOOTH_BASALT.defaultBlockState();
	}
}
