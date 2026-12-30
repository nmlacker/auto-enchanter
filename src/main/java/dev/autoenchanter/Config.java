package dev.autoenchanter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Settings, saved to config/autoenchanter.json. */
public final class Config {
	private static final Logger LOGGER = LoggerFactory.getLogger("autoenchanter");
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static Config instance;

	/** Books to roll for: enchantment id to the lowest acceptable level. A run ends once each was found. */
	public Map<String, Integer> goals = new TreeMap<>();
	/** Books to keep whenever they turn up: enchantment id to the lowest level worth keeping. */
	public Map<String, Integer> alwaysKeep = new TreeMap<>();
	/** Keep any book holding an enchantment at its maximum level. */
	public boolean keepMaxBooks = true;
	/** Tables cannot put e.g. Efficiency V on a book; when set, the best level they can give counts as maximum. */
	public boolean bestTableLevelCountsAsMax = true;
	/** Do not roll for books the player carries already. */
	public boolean countOwnedBooks = true;
	public boolean autoDisenchant = true;
	public boolean useTorches = true;
	/** Also remove torches that this mod did not place. */
	public boolean moveExistingTorches = false;
	public boolean removeTorchesWhenDone = true;
	/** Reroll with the cheapest button when no offer shows a wanted book. */
	public boolean cheapRerolls = true;
	/** Ticks between actions. */
	public int actionDelay = 3;

	public static Config get() {
		if (instance == null) {
			instance = load();
		}
		return instance;
	}

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("autoenchanter.json");
	}

	private static Config load() {
		Config config = null;
		if (Files.exists(path())) {
			try {
				config = GSON.fromJson(Files.readString(path()), Config.class);
			} catch (IOException | JsonParseException e) {
				LOGGER.error("Could not read {}, using default settings", path(), e);
			}
		}
		if (config == null) {
			config = new Config();
		}
		if (config.goals == null) {
			config.goals = new TreeMap<>();
		}
		if (config.alwaysKeep == null) {
			config.alwaysKeep = new TreeMap<>();
		}
		config.goals.values().removeIf(level -> level == null || level < 1);
		config.alwaysKeep.values().removeIf(level -> level == null || level < 1);
		config.actionDelay = Math.clamp(config.actionDelay, 1, 20);
		return config;
	}

	public void save() {
		try {
			Files.createDirectories(path().getParent());
			Files.writeString(path(), GSON.toJson(this));
		} catch (IOException e) {
			LOGGER.error("Could not save {}", path(), e);
		}
	}
}
