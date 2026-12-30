package dev.autoenchanter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Enchantments with a level each. Clicking a row steps through its levels, right-clicking clears it. */
final class EnchantListWidget extends ScrollList<EnchantOdds.Entry> {
	private final CompletableFuture<EnchantOdds> odds;
	private final Map<String, Integer> levels;
	private final boolean tableOnly;
	private final Runnable onChange;

	EnchantListWidget(int x, int y, int width, int height, Component title, CompletableFuture<EnchantOdds> odds, Map<String, Integer> levels,
		boolean tableOnly, Runnable onChange) {
		super(x, y, width, height, title, 12);
		this.odds = odds;
		this.levels = levels;
		this.tableOnly = tableOnly;
		this.onChange = onChange;
	}

	@Override
	protected List<EnchantOdds.Entry> rows() {
		return !this.odds.isDone() ? List.of()
			: this.odds.join().entries().stream().filter(entry -> !this.tableOnly || entry.bestTableLevel > 0).toList();
	}

	private int topLevel(EnchantOdds.Entry entry) {
		return this.tableOnly ? entry.bestTableLevel : entry.maxLevel;
	}

	@Override
	protected boolean isSelected(EnchantOdds.Entry entry) {
		return this.levels.containsKey(entry.id);
	}

	@Override
	protected void clickRow(EnchantOdds.Entry entry, int button) {
		// Highest level first, as that is what most people want, then down to "off".
		int next = button == 1 ? 0 : this.levels.containsKey(entry.id) ? this.levels.get(entry.id) - 1 : this.topLevel(entry);
		if (next > 0) {
			this.levels.put(entry.id, Math.min(next, this.topLevel(entry)));
		} else {
			this.levels.remove(entry.id);
		}
		this.onChange.run();
	}

	/** Whether the player carries this wanted book already. */
	private boolean isOwned(EnchantOdds.Entry entry) {
		Integer level = this.levels.get(entry.id);
		Minecraft mc = Minecraft.getInstance();
		return !this.tableOnly && level != null && mc.player != null && Config.get().countOwnedBooks
			&& OwnedBooks.has(mc.player.getInventory(), entry, level);
	}

	@Override
	protected void drawRow(Font font, EnchantOdds.Entry entry, int left, int y, int right) {
		Integer level = this.levels.get(entry.id);
		Component levelText = level == null ? Component.literal("-") : Component.translatable("enchantment.level." + level);
		int levelWidth = font.width(levelText);
		boolean elsewhere = level != null && level > entry.bestTableLevel && !entry.fromTwoBooks(level);
		int color = this.isOwned(entry) ? 0xFF7FE07F : elsewhere ? 0xFFFF9E4A : level != null ? 0xFFFFE066 : 0xFFD0D0D0;
		this.text(font, trim(font, entry.holder.value().description(), right - left - 4 - levelWidth), left, y + 2, color);
		this.text(font, levelText.getVisualOrderText(), right - levelWidth, y + 2, color);
	}

	@Override
	protected List<FormattedCharSequence> tooltipFor(Font font, EnchantOdds.Entry entry) {
		int level = this.levels.getOrDefault(entry.id, this.topLevel(entry));
		List<Component> text = new ArrayList<>();
		if (this.isOwned(entry)) {
			text.add(Component.translatable("autoenchanter.tooltip.owned").withStyle(ChatFormatting.GREEN));
		}
		if (level > entry.bestTableLevel) {
			text.add(BookSources.title(entry, level));
			text.addAll(BookSources.of(entry, level));
			if (entry.fromTwoBooks(level)) {
				text.add(Component.translatable("autoenchanter.tooltip.combine", Engine.name(entry, entry.bestTableLevel)));
			} else if (entry.bestTableLevel > 0) {
				text.add(Component.translatable("autoenchanter.tooltip.capped", Engine.name(entry, entry.bestTableLevel)));
			}
		} else {
			text.add(Component.translatable("autoenchanter.tooltip.row", entry.holder.value().description()));
		}
		return wrap(font, text);
	}
}
