package dev.autoenchanter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** The best-in-slot enchantments for a piece of gear, all at their highest level. */
record Preset(String key, Item icon, List<String> enchantments) {
	static final List<Preset> ALL = List.of(
		of("sword_sharpness", Items.NETHERITE_SWORD, "sharpness", "looting", "sweeping_edge", "fire_aspect", "unbreaking", "mending"),
		of("sword_smite", Items.NETHERITE_SWORD, "smite", "looting", "sweeping_edge", "fire_aspect", "unbreaking", "mending"),
		of("spear", Items.NETHERITE_SPEAR, "sharpness", "lunge", "looting", "fire_aspect", "unbreaking", "mending"),
		of("mace_density", Items.MACE, "density", "wind_burst", "fire_aspect", "unbreaking", "mending"),
		of("mace_breach", Items.MACE, "breach", "wind_burst", "fire_aspect", "unbreaking", "mending"),
		of("pickaxe_fortune", Items.NETHERITE_PICKAXE, "efficiency", "fortune", "unbreaking", "mending"),
		of("pickaxe_silk_touch", Items.NETHERITE_PICKAXE, "efficiency", "silk_touch", "unbreaking", "mending"),
		of("axe", Items.NETHERITE_AXE, "sharpness", "efficiency", "silk_touch", "unbreaking", "mending"),
		of("shovel", Items.NETHERITE_SHOVEL, "efficiency", "silk_touch", "unbreaking", "mending"),
		of("hoe", Items.NETHERITE_HOE, "efficiency", "fortune", "unbreaking", "mending"),
		of("bow_infinity", Items.BOW, "power", "punch", "flame", "infinity", "unbreaking"),
		of("bow_mending", Items.BOW, "power", "punch", "flame", "unbreaking", "mending"),
		of("crossbow_piercing", Items.CROSSBOW, "piercing", "quick_charge", "unbreaking", "mending"),
		of("crossbow_multishot", Items.CROSSBOW, "multishot", "quick_charge", "unbreaking", "mending"),
		of("trident_loyalty", Items.TRIDENT, "impaling", "loyalty", "channeling", "unbreaking", "mending"),
		of("trident_riptide", Items.TRIDENT, "impaling", "riptide", "unbreaking", "mending"),
		of("fishing_rod", Items.FISHING_ROD, "luck_of_the_sea", "lure", "unbreaking", "mending"),
		of("helmet", Items.NETHERITE_HELMET, "protection", "respiration", "aqua_affinity", "unbreaking", "mending"),
		of("chestplate", Items.NETHERITE_CHESTPLATE, "protection", "unbreaking", "mending"),
		of("leggings", Items.NETHERITE_LEGGINGS, "protection", "swift_sneak", "unbreaking", "mending"),
		of("boots", Items.NETHERITE_BOOTS, "protection", "feather_falling", "depth_strider", "soul_speed", "unbreaking", "mending"),
		of("elytra", Items.ELYTRA, "unbreaking", "mending"),
		of("shield", Items.SHIELD, "unbreaking", "mending")
	);

	private static Preset of(String key, Item icon, String... enchantments) {
		return new Preset(key, icon, List.of(enchantments).stream().map(name -> "minecraft:" + name).toList());
	}

	ItemStack iconStack() {
		return new ItemStack(this.icon);
	}

	/** Enchantment id to level. Leaves out anything a data pack removed. */
	Map<String, Integer> goals(EnchantOdds odds) {
		Map<String, Integer> goals = new LinkedHashMap<>();
		for (String id : this.enchantments) {
			EnchantOdds.Entry entry = odds.entry(id);
			if (entry != null) {
				goals.put(id, entry.maxLevel);
			}
		}
		return goals;
	}
}
