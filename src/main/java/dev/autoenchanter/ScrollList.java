package dev.autoenchanter;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** A titled, scrolling list of clickable rows. */
abstract class ScrollList<T> extends DrawnWidget {
	private static final int HEADER = 14;

	private final int rowHeight;
	private double scroll;

	ScrollList(int x, int y, int width, int height, Component title, int rowHeight) {
		super(x, y, width, height, title);
		this.rowHeight = rowHeight;
	}

	protected abstract List<T> rows();

	protected abstract boolean isSelected(T row);

	protected abstract void drawRow(Font font, T row, int left, int y, int right);

	protected abstract void clickRow(T row, int button);

	protected abstract List<FormattedCharSequence> tooltipFor(Font font, T row);

	private int listTop() {
		return this.getY() + HEADER;
	}

	private int listBottom() {
		return this.getBottom() - 2;
	}

	private double maxScroll() {
		return Math.max(0, this.rows().size() * this.rowHeight - (this.listBottom() - this.listTop()));
	}

	private int rowAt(double mouseX, double mouseY) {
		if (mouseX < this.getX() || mouseX >= this.getRight() || mouseY < this.listTop() || mouseY >= this.listBottom()) {
			return -1;
		}
		int index = (int) ((mouseY - this.listTop() + this.scroll) / this.rowHeight);
		return index < this.rows().size() ? index : -1;
	}

	@Override
	protected boolean isValidClickButton(MouseButtonInfo button) {
		return button.button() == 0 || button.button() == 1;
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubleClick) {
		int index = this.rowAt(event.x(), event.y());
		if (index >= 0) {
			this.clickRow(this.rows().get(index), event.button());
		}
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		this.scroll = Math.clamp(this.scroll - scrollY * this.rowHeight * 2, 0, this.maxScroll());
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

		List<T> rows = this.rows();
		int hovered = this.rowAt(mouseX, mouseY);
		this.scroll = Math.min(this.scroll, this.maxScroll());
		this.clip(left + 1, this.listTop(), right - 1, this.listBottom());
		for (int i = 0; i < rows.size(); i++) {
			int y = this.listTop() + i * this.rowHeight - (int) this.scroll;
			if (y + this.rowHeight <= this.listTop() || y >= this.listBottom()) {
				continue;
			}
			if (this.isSelected(rows.get(i))) {
				this.fill(left + 1, y, right - 3, y + this.rowHeight, 0xFF3D2A5C);
			}
			if (i == hovered) {
				this.fill(left + 1, y, right - 3, y + this.rowHeight, 0x30FFFFFF);
			}
			this.drawRow(font, rows.get(i), left + 4, y, right - 6);
		}
		this.endClip();

		if (this.maxScroll() > 0) {
			int track = this.listBottom() - this.listTop();
			int thumb = Math.max(8, track * track / (rows.size() * this.rowHeight));
			int y = this.listTop() + (int) ((track - thumb) * this.scroll / this.maxScroll());
			this.fill(right - 3, y, right - 1, y + thumb, 0xFF9A78CC);
		}
		if (hovered >= 0) {
			this.tooltip(font, this.tooltipFor(font, rows.get(hovered)), mouseX, mouseY);
		}
	}

	protected static FormattedCharSequence trim(Font font, Component text, int width) {
		return Component.literal(font.plainSubstrByWidth(text.getString(), width)).getVisualOrderText();
	}

	protected static List<FormattedCharSequence> wrap(Font font, List<Component> lines) {
		return lines.stream().flatMap(line -> font.split(line, 220).stream()).toList();
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		this.defaultButtonNarrationText(output);
	}
}
