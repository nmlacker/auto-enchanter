package dev.autoenchanter;

import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/** A widget that draws itself with calls that work in every supported game version. */
abstract class DrawnWidget extends AbstractWidget {
	private GuiGraphics graphics;

	DrawnWidget(int x, int y, int width, int height, Component message) {
		super(x, y, width, height, message);
	}

	protected abstract void draw(int mouseX, int mouseY);

	@Override
	protected final void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float a) {
		this.graphics = graphics;
		this.draw(mouseX, mouseY);
	}

	protected final void fill(int left, int top, int right, int bottom, int color) {
		this.graphics.fill(left, top, right, bottom, color);
	}

	protected final void outline(int x, int y, int width, int height, int color) {
		this.graphics.renderOutline(x, y, width, height, color);
	}

	protected final void text(Font font, FormattedCharSequence text, int x, int y, int color) {
		this.graphics.drawString(font, text, x, y, color);
	}

	protected final void item(ItemStack stack, int x, int y) {
		this.graphics.renderItem(stack, x, y);
	}

	protected final void clip(int left, int top, int right, int bottom) {
		this.graphics.enableScissor(left, top, right, bottom);
	}

	protected final void endClip() {
		this.graphics.disableScissor();
	}

	protected final void tooltip(Font font, List<FormattedCharSequence> lines, int mouseX, int mouseY) {
		this.graphics.setTooltipForNextFrame(font, lines, mouseX, mouseY);
	}
}
