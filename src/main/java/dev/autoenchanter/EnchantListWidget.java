package dev.autoenchanter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;

/** A scrolling list of enchantments. Clicking a row steps through its levels, right-clicking clears it. */
final class EnchantListWidget extends DrawnWidget {
	private static final int ROW = 12;
	private static final int HEADER = 14;

	private final Map<String, Integer> levels;
	private final boolean tableOnly;
	private final Runnable onChange;
	private @Nullable CompletableFuture<EnchantOdds> odds;
	private @Nullable Function<EnchantOdds, Component> footer;
	private @Nullable Component footerText;
	private int footerAge;
	private double scroll;

	EnchantListWidget(int x, int y, int width, int height, Component title, Map<String, Integer> levels, boolean tableOnly, Runnable onChange) {
		super(x, y, width, height, title);
		this.levels = levels;
		this.tableOnly = tableOnly;
		this.onChange = onChange;
	}

	void setOdds(CompletableFuture<EnchantOdds> odds) {
		this.odds = odds;
	}

	void setFooter(Function<EnchantOdds, Component> footer) {
		this.footer = footer;
	}

	private List<EnchantOdds.Entry> rows() {
		return this.odds == null || !this.odds.isDone() ? List.of()
			: this.odds.join().entries().stream().filter(entry -> !this.tableOnly || entry.bestTableLevel > 0).toList();
	}

	private int topLevel(EnchantOdds.Entry entry) {
		return this.tableOnly ? entry.bestTableLevel : entry.maxLevel;
	}

	private int listTop() {
		return this.getY() + HEADER;
	}

	private int listBottom() {
		return this.getBottom() - (this.footer == null ? 2 : 32);
	}

	private double maxScroll() {
		return Math.max(0, this.rows().size() * ROW - (this.listBottom() - this.listTop()));
	}

	private EnchantOdds.@Nullable Entry entryAt(double mouseX, double mouseY) {
		if (mouseX < this.getX() || mouseX >= this.getRight() || mouseY < this.listTop() || mouseY >= this.listBottom()) {
			return null;
		}
		List<EnchantOdds.Entry> rows = this.rows();
		int index = (int) ((mouseY - this.listTop() + this.scroll) / ROW);
		return index < rows.size() ? rows.get(index) : null;
	}

	@Override
	protected boolean isValidClickButton(MouseButtonInfo button) {
		return button.button() == 0 || button.button() == 1;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubleClick) {
		EnchantOdds.Entry entry = this.entryAt(event.x(), event.y());
		if (entry == null) {
			return;
		}
		// Highest level first, as that is what most people want, then down to "off".
		int next = event.button() == 1 ? 0 : this.levels.containsKey(entry.id) ? this.levels.get(entry.id) - 1 : this.topLevel(entry);
		if (next > 0) {
			this.levels.put(entry.id, Math.min(next, this.topLevel(entry)));
		} else {
			this.levels.remove(entry.id);
		}
		this.footerText = null;
		this.onChange.run();
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		this.scroll = Math.clamp(this.scroll - scrollY * ROW * 2, 0, this.maxScroll());
		return true;
	}

	@Override
	protected void draw(int mouseX, int mouseY) {
		Font font = Minecraft.getInstance().font;
		int left = this.getX();
		int right = this.getRight();
		this.fill(left, this.getY(), right, this.getBottom(), 0xE0181420);
		this.outline(left, this.getY(), this.getWidth(), this.getHeight(), 0xFF6B4C9A);
		this.text(font, trim(font, this.getMessage(), this.getWidth() - 8), left + 4, this.getY() + 4, 0xFFE0C8FF);

		List<EnchantOdds.Entry> rows = this.rows();
		EnchantOdds.Entry hovered = this.active ? this.entryAt(mouseX, mouseY) : null;
		this.scroll = Math.min(this.scroll, this.maxScroll());
		this.clip(left + 1, this.listTop(), right - 1, this.listBottom());
		for (int i = 0; i < rows.size(); i++) {
			int y = this.listTop() + i * ROW - (int) this.scroll;
			if (y + ROW <= this.listTop() || y >= this.listBottom()) {
				continue;
			}
			EnchantOdds.Entry entry = rows.get(i);
			Integer level = this.levels.get(entry.id);
			if (level != null) {
				this.fill(left + 1, y, right - 3, y + ROW, 0xFF3D2A5C);
			}
			if (entry == hovered) {
				this.fill(left + 1, y, right - 3, y + ROW, 0x30FFFFFF);
			}
			Component levelText = level == null ? Component.literal("-") : Component.translatable("enchantment.level." + level);
			int levelWidth = font.width(levelText);
			boolean elsewhere = level != null && level > entry.bestTableLevel;
			int color = elsewhere ? 0xFFFF9E4A : level != null ? 0xFFFFE066 : this.active ? 0xFFD0D0D0 : 0xFF808080;
			this.text(font, trim(font, entry.holder.value().description(), this.getWidth() - 14 - levelWidth), left + 4, y + 2, color);
			this.text(font, levelText.getVisualOrderText(), right - 6 - levelWidth, y + 2, color);
		}
		this.endClip();

		if (this.maxScroll() > 0) {
			int track = this.listBottom() - this.listTop();
			int thumb = Math.max(8, track * track / (rows.size() * ROW));
			int y = this.listTop() + (int) ((track - thumb) * this.scroll / this.maxScroll());
			this.fill(right - 3, y, right - 1, y + thumb, 0xFF9A78CC);
		}

		if (this.footer != null) {
			// The odds are not free to compute, so do not redo them every frame.
			if (this.footerText == null || ++this.footerAge > 20) {
				this.footerAge = 0;
				this.footerText = this.odds != null && this.odds.isDone() ? this.footer.apply(this.odds.join()) : Component.translatable("autoenchanter.panel.loading");
			}
			int y = this.listBottom() + 2;
			this.fill(left + 1, this.listBottom(), right - 1, this.listBottom() + 1, 0xFF6B4C9A);
			for (FormattedCharSequence line : font.split(this.footerText, this.getWidth() - 8).stream().limit(3).toList()) {
				this.text(font, line, left + 4, y, 0xFFB0B0B0);
				y += 10;
			}
		}

		if (hovered != null) {
			this.tooltip(font, this.tooltipFor(font, hovered), mouseX, mouseY);
		}
	}

	private List<FormattedCharSequence> tooltipFor(Font font, EnchantOdds.Entry entry) {
		int level = this.levels.getOrDefault(entry.id, this.topLevel(entry));
		List<Component> text = new ArrayList<>();
		if (level > entry.bestTableLevel) {
			text.add(BookSources.title(entry, level));
			text.addAll(BookSources.of(entry, level));
			if (entry.bestTableLevel > 0) {
				text.add(Component.translatable("autoenchanter.tooltip.capped", Engine.name(entry, entry.bestTableLevel)));
			}
		} else {
			text.add(Component.translatable("autoenchanter.tooltip.row", entry.holder.value().description()));
		}
		return text.stream().flatMap(line -> font.split(line, 220).stream()).toList();
	}

	private static FormattedCharSequence trim(Font font, Component text, int width) {
		return Component.literal(font.plainSubstrByWidth(text.getString(), width)).getVisualOrderText();
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		this.defaultButtonNarrationText(output);
	}
}
