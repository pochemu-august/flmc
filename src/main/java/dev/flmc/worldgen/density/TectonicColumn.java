package dev.flmc.worldgen.density;

/**
 * Pure-primitive 2D tectonic column cache entry.
 * Holds zero object references to world, chunk, or registry instances so thread-local caches cannot leak memory.
 */
public final class TectonicColumn {
	public int blockX = Integer.MIN_VALUE;
	public int blockZ = Integer.MIN_VALUE;
	public long modelId = Long.MIN_VALUE;

	public float surfaceElevation;
	public float preliminarySurface;
	public float aquiferSurface;

	public float continentsRouter;
	public float surfaceErosion;
	public float surfaceRidges;
	public float temperatureRouter;
	public float vegetationRouter;

	public float mountainMask;
	public float reliefFactor;
	public float coastalCliffMask;
	public float rainShadow;

	public float volcanoProximity;
	public float volcanoCrater;

	public float aridKarstMask;
	public float humidKarstMask;

	public float riverMask;
	public float swampMask;
	public float beachSandMask;

	/**
	 * Invalidates this cache slot.
	 */
	public void clear() {
		this.modelId = Long.MIN_VALUE;
		this.blockX = Integer.MIN_VALUE;
		this.blockZ = Integer.MIN_VALUE;
	}
}
