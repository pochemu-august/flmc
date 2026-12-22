package dev.flmc.worldgen.density;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.util.Interval;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Custom Minecraft 26.4.1 {@link DensityFunction} exposing 2D and 3D fields from {@link TectonicWorldModel}.
 * <p>
 * Instances compiled under the same {@link CompileContext} share a single {@link TectonicWorldModel} via a
 * weak-keyed map so unloaded world contexts are automatically eligible for garbage collection without leaking
 * {@code ServerLevel} or {@code RandomState} instances.
 */
public record TectonicFieldFunction(FieldType field) implements DensityFunction {
	private static final int AXES_XZ = 1 | 4;
	private static final int AXES_XYZ = 1 | 2 | 4;

	public static final MapCodec<TectonicFieldFunction> CODEC = RecordCodecBuilder.mapCodec(instance ->
		instance.group(
			FieldType.CODEC.fieldOf("field").forGetter(TectonicFieldFunction::field)
		).apply(instance, TectonicFieldFunction::new)
	);

	private static final Map<CompileContext, TectonicWorldModel> MODEL_BY_CONTEXT =
		Collections.synchronizedMap(new WeakHashMap<>());

	private static TectonicWorldModel getOrCreateModel(CompileContext ctx) {
		synchronized (MODEL_BY_CONTEXT) {
			return MODEL_BY_CONTEXT.computeIfAbsent(ctx, TectonicWorldModel::new);
		}
	}

	/**
	 * Clears cached model entries and the calling thread's L1 column cache.
	 */
	public static void clearCaches() {
		synchronized (MODEL_BY_CONTEXT) {
			MODEL_BY_CONTEXT.clear();
		}
		TectonicWorldModel.clearThreadCache();
	}

	@Override
	public DensitySampler compileSampler(CompileContext context) {
		TectonicWorldModel model = getOrCreateModel(context);
		return this.field.is3D() ? new Sampler3D(model, this.field) : new Sampler2D(model, this.field);
	}

	@Override
	public DensityFunction rewriteChildren(DfRewriteRule rule) {
		return this;
	}

	@Override
	public Interval range() {
		return this.field.range();
	}

	@Override
	public int domainAxes() {
		return this.field.is3D() ? AXES_XYZ : AXES_XZ;
	}

	@Override
	public MapCodec<? extends DensityFunction> codec() {
		return CODEC;
	}

	/**
	 * Enumerates all 2D and 3D geological fields exposed to worldgen JSON configurations.
	 */
	public enum FieldType implements StringRepresentable {
		SURFACE_ELEVATION("surface_elevation", false, Interval.of(-40.0f, 260.0f)),
		PRELIMINARY_SURFACE("preliminary_surface", false, Interval.of(-60.0f, 256.0f)),
		CONTINENTS_ROUTER("continents_router", false, Interval.of(-1.2f, 1.0f)),
		TEMPERATURE_ROUTER("temperature_router", false, Interval.of(-1.0f, 1.0f)),
		VEGETATION_ROUTER("vegetation_router", false, Interval.of(-1.0f, 1.0f)),
		MOUNTAIN_MASK("mountain_mask", false, Interval.of(0.0f, 1.0f)),
		COASTAL_CLIFF_MASK("coastal_cliff_mask", false, Interval.of(0.0f, 1.0f)),
		RAIN_SHADOW("rain_shadow", false, Interval.of(-0.6f, 0.5f)),
		VOLCANO_PROXIMITY("volcano_proximity", false, Interval.of(0.0f, 1.0f)),
		VOLCANO_CRATER("volcano_crater", false, Interval.of(0.0f, 1.0f)),
		ARID_KARST_MASK("arid_karst_mask", false, Interval.of(0.0f, 1.0f)),
		HUMID_KARST_MASK("humid_karst_mask", false, Interval.of(0.0f, 1.0f)),
		RIVER_MASK("river_mask", false, Interval.of(0.0f, 1.0f)),
		SWAMP_MASK("swamp_mask", false, Interval.of(0.0f, 1.0f)),

		EROSION_ROUTER_3D("erosion_router_3d", true, Interval.of(-1.0f, 1.0f)),
		RIDGES_ROUTER_3D("ridges_router_3d", true, Interval.of(-1.05f, 1.05f)),
		DEPTH_ROUTER_3D("depth_router_3d", true, Interval.of(-1.5f, 1.5f)),
		TERRAIN_3D_DENSITY("terrain_3d_density", true, Interval.of(-4.0f, 4.0f)),
		CAVE_ROOF_SEAL_3D("cave_roof_seal_3d", true, Interval.of(0.0f, 1.0f));

		public static final StringRepresentable.EnumCodec<FieldType> CODEC = StringRepresentable.fromEnum(FieldType::values);

		private final String id;
		private final boolean is3D;
		private final Interval range;

		FieldType(String id, boolean is3D, Interval range) {
			this.id = id;
			this.is3D = is3D;
			this.range = range;
		}

		@Override
		public String getSerializedName() {
			return this.id;
		}

		public boolean is3D() {
			return this.is3D;
		}

		public Interval range() {
			return this.range;
		}

		public float extract2D(TectonicColumn col) {
			return switch (this) {
				case SURFACE_ELEVATION -> col.surfaceElevation;
				case PRELIMINARY_SURFACE -> col.preliminarySurface;
				case CONTINENTS_ROUTER -> col.continentsRouter;
				case TEMPERATURE_ROUTER -> col.temperatureRouter;
				case VEGETATION_ROUTER -> col.vegetationRouter;
				case MOUNTAIN_MASK -> col.mountainMask;
				case COASTAL_CLIFF_MASK -> col.coastalCliffMask;
				case RAIN_SHADOW -> col.rainShadow;
				case VOLCANO_PROXIMITY -> col.volcanoProximity;
				case VOLCANO_CRATER -> col.volcanoCrater;
				case ARID_KARST_MASK -> col.aridKarstMask;
				case HUMID_KARST_MASK -> col.humidKarstMask;
				case RIVER_MASK -> col.riverMask;
				case SWAMP_MASK -> col.swampMask;
				default -> 0.0f;
			};
		}

		public float extract3D(TectonicWorldModel model, TectonicColumn col, int x, int y, int z) {
			return switch (this) {
				case EROSION_ROUTER_3D -> model.sampleErosion3D(col, y);
				case RIDGES_ROUTER_3D -> model.sampleRidges3D(col, y);
				case DEPTH_ROUTER_3D -> model.sampleDepth3D(col, y);
				case TERRAIN_3D_DENSITY -> model.sampleTerrain3D(col, x, y, z);
				case CAVE_ROOF_SEAL_3D -> model.sampleCaveRoofSeal3D(col, x, y, z);
				default -> extract2D(col);
			};
		}
	}

	private record Sampler2D(TectonicWorldModel model, FieldType field) implements DensitySampler {
		@Override
		public void sampleVolume(SamplerContext context, DensityBuffer buffer, DensityVolume volume) {
			int sizeX = volume.sizeX();
			int sizeY = volume.sizeY();
			int sizeZ = volume.sizeZ();
			for (int ix = 0; ix < sizeX; ix++) {
				int bx = volume.blockX(ix);
				for (int iz = 0; iz < sizeZ; iz++) {
					int bz = volume.blockZ(iz);
					float val = this.field.extract2D(this.model.sampleColumn(bx, bz));
					buffer.setRange(volume.indexUnchecked(ix, 0, iz), sizeY, val);
				}
			}
		}

		@Override
		public float sampleValue(SamplerContext context, int x, int y, int z) {
			return this.field.extract2D(this.model.sampleColumn(x, z));
		}
	}

	private record Sampler3D(TectonicWorldModel model, FieldType field) implements DensitySampler {
		@Override
		public void sampleVolume(SamplerContext context, DensityBuffer buffer, DensityVolume volume) {
			int sizeX = volume.sizeX();
			int sizeY = volume.sizeY();
			int sizeZ = volume.sizeZ();
			for (int ix = 0; ix < sizeX; ix++) {
				int bx = volume.blockX(ix);
				for (int iz = 0; iz < sizeZ; iz++) {
					int bz = volume.blockZ(iz);
					TectonicColumn col = this.model.sampleColumn(bx, bz);
					int baseIdx = volume.indexUnchecked(ix, 0, iz);
					for (int iy = 0; iy < sizeY; iy++) {
						int by = volume.blockY(iy);
						buffer.set(baseIdx + iy, this.field.extract3D(this.model, col, bx, by, bz));
					}
				}
			}
		}

		@Override
		public float sampleValue(SamplerContext context, int x, int y, int z) {
			TectonicColumn col = this.model.sampleColumn(x, z);
			return this.field.extract3D(this.model, col, x, y, z);
		}
	}
}
