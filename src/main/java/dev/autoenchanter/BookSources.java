package dev.autoenchanter;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.world.flag.FeatureFlags;

/**
 * Where to get books that an enchanting table cannot make.
 *
 * <p>Trades and random loot follow the synced enchantment tags. The other places are fixed lists in the game's loot tables, which
 * clients never receive, so those are written out here.
 */
final class BookSources {
	private static final Set<String> VAULT = Set.of("riptide", "loyalty", "channeling", "impaling", "mending",
		"sharpness", "bane_of_arthropods", "efficiency", "fortune", "silk_touch", "feather_falling");
	private static final Set<String> OMINOUS_VAULT = Set.of("breach", "density", "knockback", "punch", "smite", "looting", "multishot");

	private BookSources() {
	}

	/** One line per source, best first. */
	static List<Component> of(EnchantOdds.Entry entry, int level) {
		List<Component> sources = new ArrayList<>();
		if (level > 1) {
			sources.add(source("anvil", Engine.name(entry, level - 1)));
		}
		if (entry.holder.is(EnchantmentTags.TRADEABLE)) {
			Minecraft mc = Minecraft.getInstance();
			boolean rebalanced = mc.level != null && mc.level.enabledFeatures().contains(FeatureFlags.TRADE_REBALANCE);
			sources.add(source(rebalanced ? "librarian_rebalanced" : "librarian"));
		}
		if (entry.id.startsWith("minecraft:")) {
			String name = entry.id.substring("minecraft:".length());
			if (VAULT.contains(name)) {
				sources.add(source("vault"));
			}
			if (OMINOUS_VAULT.contains(name) || name.equals("wind_burst") && level == 1) {
				sources.add(source("ominous_vault"));
			}
			if (name.equals("swift_sneak")) {
				sources.add(source("ancient_city"));
			}
			if (name.equals("soul_speed")) {
				sources.add(source("nether"));
			}
		}
		if (entry.holder.is(EnchantmentTags.ON_RANDOM_LOOT)) {
			sources.add(source("chests"));
			if (entry.fromLevel30(level)) {
				sources.add(source("fishing"));
			}
		}
		if (sources.isEmpty()) {
			sources.add(source("unknown"));
		}
		return sources;
	}

	static Component title(EnchantOdds.Entry entry, int level) {
		return Component.translatable("autoenchanter.source.title", Engine.name(entry, level)).withStyle(ChatFormatting.GOLD);
	}

	private static Component source(String key, Object... args) {
		return Component.literal("- ").append(Component.translatable("autoenchanter.source." + key, args)).withStyle(ChatFormatting.GRAY);
	}
}
