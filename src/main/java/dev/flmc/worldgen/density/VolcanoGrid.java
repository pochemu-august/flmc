package dev.flmc.worldgen.density;

import dev.flmc.worldgen.math.GeoMath;

/**
 * Shared deterministic cellular hotspot locator for stratovolcanoes, used identically by both
 * {@link TectonicWorldModel} and surface geothermal features so hot springs always align with actual volcanoes.
 */
public final class VolcanoGrid {
	public static final double BASE_CELL_SIZE = 1600.0;
	public static final float BASE_SPAWN_CHANCE = 0.22f;
	public static final float MIN_SPAWN_CHANCE = 0.04f;
	public static final float MAX_SPAWN_CHANCE = 0.60f;

	public static final double JITTER_MARGIN = 0.20;
	public static final double JITTER_SPAN = 0.60;

	public static final float MIN_CONE_RADIUS = 230.0f;
	public static final float CONE_RADIUS_VARIATION = 90.0f;
	public static final float INFLUENCE_RADIUS_MULTIPLIER = 1.55f;

	public static final float OCEANIC_VOLCANO_MAX_CONT = -0.36f;
	public static final float CONTINENTAL_VOLCANO_MIN_CONT = 0.14f;

	private VolcanoGrid() {
	}

	/**
	 * Computes the effective volcano grid cell size in blocks for a configured frequency multiplier.
	 */
	public static double cellSizeForFrequency(float frequency) {
		float safeFreq = Float.isFinite(frequency) ? Math.max(0.1f, frequency) : 1.0f;
		return BASE_CELL_SIZE / Math.sqrt(safeFreq);
	}

	/**
	 * Computes the per-cell spawn probability for a configured frequency multiplier.
	 */
	public static float spawnChanceForFrequency(float frequency) {
		float safeFreq = Float.isFinite(frequency) ? frequency : 1.0f;
		return Math.clamp(BASE_SPAWN_CHANCE * safeFreq, MIN_SPAWN_CHANCE, MAX_SPAWN_CHANCE);
	}

	/**
	 * Estimates normalized volcano proximity {@code [0, 1]} at {@code (blockX, blockZ)} using double-precision offsets
	 * so precision is preserved even at extreme world coordinates ({@code |X|, |Z| > 10,000,000}).
	 */
	public static float estimateProximity(int blockX, int blockZ, long volcanoSeed, float frequency) {
		double cellSize = cellSizeForFrequency(frequency);
		long baseCx = (long) Math.floor((double) blockX / cellSize);
		long baseCz = (long) Math.floor((double) blockZ / cellSize);
		float spawnChance = spawnChanceForFrequency(frequency);
		float bestProx = 0.0f;

		for (int dx = -1; dx <= 1; dx++) {
			int cx = (int) (baseCx + dx);
			for (int dz = -1; dz <= 1; dz++) {
				int cz = (int) (baseCz + dz);
				long h = GeoMath.cellHash(volcanoSeed, cx, cz);
				if (GeoMath.hashFloat01(h, 1) > spawnChance) {
					continue;
				}
				double vx = ((double) (baseCx + dx) + JITTER_MARGIN + JITTER_SPAN * GeoMath.hashFloat01(h, 2)) * cellSize;
				double vz = ((double) (baseCz + dz) + JITTER_MARGIN + JITTER_SPAN * GeoMath.hashFloat01(h, 3)) * cellSize;
				double ddx = (double) blockX - vx;
				double ddz = (double) blockZ - vz;
				float coneRadius = MIN_CONE_RADIUS + CONE_RADIUS_VARIATION * GeoMath.hashFloat01(h, 4);
				float influenceRadius = coneRadius * INFLUENCE_RADIUS_MULTIPLIER;
				double distSq = ddx * ddx + ddz * ddz;
				if (distSq < (double) influenceRadius * (double) influenceRadius) {
					float prox = 1.0f - GeoMath.smootherstep(0.0f, influenceRadius, (float) Math.sqrt(distSq));
					bestProx = Math.max(bestProx, prox);
				}
			}
		}
		return bestProx;
	}
}
