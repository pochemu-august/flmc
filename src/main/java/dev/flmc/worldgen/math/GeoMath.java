package dev.flmc.worldgen.math;

/**
 * Pure, stateless floating-point interpolation, ridge synthesis, and spatial hashing primitives
 * with defensive guards against division by zero and non-finite inputs.
 */
public final class GeoMath {
	private static final float MACRO_RIDGE_EPSILON = 0.0064f;
	private static final float MACRO_RIDGE_OFFSET = 0.08f;
	private static final float CRAGGY_RIDGE_EPSILON = 0.0009f;
	private static final float CRAGGY_RIDGE_OFFSET = 0.03f;
	private static final float MIN_DENOMINATOR = 1.0e-6f;
	private static final long HASH_MULT_A = 0x9E3779B97F4A7C15L;
	private static final long HASH_MULT_B = 0xC2B2AE3D27D4EB4FL;
	private static final long MIX_MULT_1 = 0xBF58476D1CE4E5B9L;
	private static final long MIX_MULT_2 = 0x94D049BB133111EBL;
	private static final int FLOAT_MANTISSA_MASK = 0xFFFFFF;
	private static final float FLOAT_MANTISSA_DIVISOR = (float) 0x1000000;

	private GeoMath() {
	}

	/**
	 * Clamps {@code x} into {@code [0, 1]}, returning {@code 0} if {@code x} is {@code NaN}.
	 */
	public static float clamp01(float x) {
		if (!(x > 0.0f)) {
			return 0.0f;
		}
		return Math.min(x, 1.0f);
	}

	/**
	 * Clamps {@code x} into {@code [min, max]}, returning {@code fallback} if {@code x} is non-finite.
	 */
	public static float clampFinite(float x, float min, float max, float fallback) {
		if (!Float.isFinite(x)) {
			return fallback;
		}
		return Math.clamp(x, min, max);
	}

	/**
	 * Linearly interpolates between {@code a} and {@code b} by factor {@code t}.
	 */
	public static float lerp(float a, float b, float t) {
		return a + (b - a) * t;
	}

	/**
	 * Cubic Hermite C1 smoothstep between {@code edge0} and {@code edge1}.
	 */
	public static float smoothstep(float edge0, float edge1, float x) {
		float span = edge1 - edge0;
		if (Math.abs(span) < MIN_DENOMINATOR) {
			return x < edge0 ? 0.0f : 1.0f;
		}
		float t = clamp01((x - edge0) / span);
		return t * t * (3.0f - 2.0f * t);
	}

	/**
	 * Quintic Perlin C2 smootherstep ({@code 6t^5 - 15t^4 + 10t^3}) with zero 1st and 2nd derivatives at both endpoints.
	 */
	public static float smootherstep(float edge0, float edge1, float x) {
		float span = edge1 - edge0;
		if (Math.abs(span) < MIN_DENOMINATOR) {
			return x < edge0 ? 0.0f : 1.0f;
		}
		float t = clamp01((x - edge0) / span);
		return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f);
	}

	/**
	 * Polynomial C1 smooth maximum of {@code a} and {@code b} with smoothing radius {@code k}.
	 */
	public static float softMax(float a, float b, float k) {
		if (k <= MIN_DENOMINATOR) {
			return Math.max(a, b);
		}
		float h = clamp01(0.5f + 0.5f * (b - a) / k);
		return lerp(a, b, h) + k * h * (1.0f - h);
	}

	/**
	 * Polynomial C1 smooth minimum of {@code a} and {@code b} with smoothing radius {@code k}.
	 */
	public static float softMin(float a, float b, float k) {
		return -softMax(-a, -b, k);
	}

	/**
	 * Broad rounded ridge envelope in {@code [0, 1]} used for macro tectonic mountain fold belts.
	 */
	public static float roundedRidge(float noiseVal, float exponent) {
		if (!Float.isFinite(noiseVal)) {
			return 0.0f;
		}
		float roundedAbs = (float) Math.sqrt(noiseVal * noiseVal + MACRO_RIDGE_EPSILON) - MACRO_RIDGE_OFFSET;
		float clamped = clamp01(roundedAbs);
		float raw = 1.0f - (float) Math.pow(clamped, exponent);
		float t = clamp01(raw);
		return t * t * (3.0f - 2.0f * t);
	}

	/**
	 * Expressive rocky alpine ridge crest in {@code [0, 1]}: preserves realistic craggy mountain ridgelines and
	 * erosional spurs while rounding only the sharpest 2-3 block apex to prevent 1-block needle artifacts.
	 */
	public static float craggyRidge(float noiseVal, float exponent) {
		if (!Float.isFinite(noiseVal)) {
			return 0.0f;
		}
		float roundedAbs = (float) Math.sqrt(noiseVal * noiseVal + CRAGGY_RIDGE_EPSILON) - CRAGGY_RIDGE_OFFSET;
		float clamped = clamp01(roundedAbs);
		return clamp01(1.0f - (float) Math.pow(clamped, exponent));
	}

	/**
	 * Smooth, differentiable sign function {@code x / sqrt(x^2 + eps)} in {@code (-1, 1)} without jump discontinuities.
	 */
	public static float smoothSign(float x, float epsilonSq) {
		if (!Float.isFinite(x)) {
			return 0.0f;
		}
		return x / (float) Math.sqrt(x * x + Math.max(1.0e-8f, epsilonSq));
	}

	/**
	 * Stafford Mix13 64-bit avalanche mixer.
	 */
	public static long mix64(long z) {
		z = (z ^ (z >>> 30)) * MIX_MULT_1;
		z = (z ^ (z >>> 27)) * MIX_MULT_2;
		return z ^ (z >>> 31);
	}

	/**
	 * Deterministic 2D grid cell hash safe across all negative and large {@code int} cell indices.
	 */
	public static long cellHash(long seed, int cellX, int cellZ) {
		long h = seed;
		h ^= (long) cellX * HASH_MULT_A;
		h = mix64(h);
		h ^= (long) cellZ * HASH_MULT_B;
		return mix64(h);
	}

	/**
	 * Extracts a uniform deterministic float in {@code [0.0, 1.0)} from a cell hash and channel index.
	 */
	public static float hashFloat01(long hash, int channel) {
		long bits = (mix64(hash + (long) channel * HASH_MULT_A) >>> 40) & FLOAT_MANTISSA_MASK;
		return (float) bits / FLOAT_MANTISSA_DIVISOR;
	}
}
