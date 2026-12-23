package dev.flmc.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.flmc.FlmcMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Thread-safe configuration container for FLMC world generation parameters.
 * Loaded from {@code config/flmc.json} during mod initialization and published via a {@code volatile} reference
 * for lock-free concurrent reads across worker threads (including C2ME).
 */
public final class FlmcConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static volatile FlmcConfig INSTANCE = new FlmcConfig();

	public float continentScale = 1.0f;
	public float climateScale = 1.0f;
	public boolean enablePlanetaryLatitude = true;
	public float planetPoleToEquatorBlocks = 11000.0f;
	public float mountainHeightScale = 1.0f;
	public float maxMountainElevation = 232.0f;

	public boolean enableVolcanoes = true;
	public float volcanoFrequency = 1.0f;

	public boolean enableKarst = true;
	public float karstIntensity = 1.0f;
	public boolean disableVanillaBadlandsPillars = true;

	public boolean enableRainShadow = true;
	public float rainShadowStrength = 1.0f;

	public float riverScale = 1.0f;
	public float lakeFrequency = 1.0f;
	public boolean enableSulfurHotSprings = true;

	public boolean restrictStructuresToFlatTerrain = true;
	public int maxStructureElevation = 116;
	public int maxStructureAdjacentStepDelta = 3;
	public int maxStructureOuterSlopeDelta = 9;

	/**
	 * Returns the active configuration snapshot.
	 */
	public static FlmcConfig get() {
		return INSTANCE;
	}

	/**
	 * Loads {@code config/flmc.json} from disk or writes a sanitized default file if absent.
	 */
	public static synchronized void load() {
		Path path = FabricLoader.getInstance().getConfigDir().resolve("flmc.json");
		if (Files.exists(path)) {
			try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
				FlmcConfig loaded = GSON.fromJson(reader, FlmcConfig.class);
				if (loaded != null) {
					loaded.sanitize();
					INSTANCE = loaded;
					return;
				}
			} catch (Exception e) {
				FlmcMod.LOGGER.warn("Failed to read config/flmc.json, falling back to defaults", e);
			}
		}
		FlmcConfig fresh = new FlmcConfig();
		fresh.sanitize();
		INSTANCE = fresh;
		save(path, fresh);
	}

	private static void save(Path path, FlmcConfig cfg) {
		try {
			Path parent = path.getParent();
			if (parent != null) {
				Files.createDirectories(parent);
			}
			try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
				GSON.toJson(cfg, writer);
			}
		} catch (IOException e) {
			FlmcMod.LOGGER.warn("Failed to write default config/flmc.json", e);
		}
	}

	/**
	 * Clamps all user-editable values into safe, finite ranges to prevent NaN/Infinity or out-of-bounds world heights.
	 */
	public void sanitize() {
		this.continentScale = clampFinite(this.continentScale, 1.0f, 0.4f, 4.0f);
		this.climateScale = clampFinite(this.climateScale, 1.0f, 0.4f, 4.0f);
		this.planetPoleToEquatorBlocks = clampFinite(this.planetPoleToEquatorBlocks, 11000.0f, 4000.0f, 40000.0f);
		this.mountainHeightScale = clampFinite(this.mountainHeightScale, 1.0f, 0.35f, 1.6f);
		this.maxMountainElevation = clampFinite(this.maxMountainElevation, 232.0f, 140.0f, 280.0f);
		this.volcanoFrequency = clampFinite(this.volcanoFrequency, 1.0f, 0.1f, 2.5f);
		this.karstIntensity = clampFinite(this.karstIntensity, 1.0f, 0.1f, 1.6f);
		this.rainShadowStrength = clampFinite(this.rainShadowStrength, 1.0f, 0.0f, 2.0f);
		this.riverScale = clampFinite(this.riverScale, 1.0f, 0.5f, 3.0f);
		this.lakeFrequency = clampFinite(this.lakeFrequency, 1.0f, 0.0f, 2.0f);
		this.maxStructureElevation = Math.clamp(this.maxStructureElevation, 80, 220);
		this.maxStructureAdjacentStepDelta = Math.clamp(this.maxStructureAdjacentStepDelta, 2, 8);
		this.maxStructureOuterSlopeDelta = Math.clamp(this.maxStructureOuterSlopeDelta, 4, 20);
	}

	private static float clampFinite(float value, float fallback, float min, float max) {
		if (!Float.isFinite(value)) {
			return fallback;
		}
		return Math.clamp(value, min, max);
	}
}
