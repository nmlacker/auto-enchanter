package dev.autoenchanter;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

/** Enchanted books the player carries already. */
final class OwnedBooks {
	private OwnedBooks() {
	}

	/** Whether the player has a book with this enchantment at this level or higher. */
	static boolean has(Inventory inventory, EnchantOdds.Entry entry, int level) {
		return inventory.getNonEquipmentItems().stream().anyMatch(stack -> level(stack, entry) >= level);
	}

	/**
	 * Up to two books to combine into the level above the given one. Only books that lose nothing in an anvil: their other
	 * enchantments, if any, must go together with everything. Books in locked slots stay there.
	 */
	static List<ItemStack> halves(Inventory inventory, EnchantOdds.Entry entry, int level) {
		List<ItemStack> halves = new ArrayList<>();
		for (int slot = 0; slot < inventory.getNonEquipmentItems().size() && halves.size() < 2; slot++) {
			ItemStack stack = inventory.getItem(slot);
			if (level(stack, entry) == level && !LockedSlots.contains(slot) && EnchantmentHelper.getEnchantmentsForCrafting(stack).keySet().stream()
				.allMatch(other -> other.equals(entry.holder) || other.value().exclusiveSet().size() == 0)) {
				halves.add(stack.copy());
			}
		}
		return halves;
	}

	private static int level(ItemStack stack, EnchantOdds.Entry entry) {
		return stack.is(Items.ENCHANTED_BOOK) ? EnchantmentHelper.getEnchantmentsForCrafting(stack).getLevel(entry.holder) : 0;
	}
}
