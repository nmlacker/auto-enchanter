package dev.autoenchanter;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Wrapped text that can change; shows nothing while empty. */
final class TextWidget extends DrawnWidget {
	TextWidget(int x, int y, int width, int height) {
		super(x, y, width, height, Component.empty());
		this.active = false;
	}

	@Override
	protected void draw(int mouseX, int mouseY) {
		if (this.getMessage().getString().isEmpty()) {
			return;
		}
		Font font = Minecraft.getInstance().font;
		int y = this.getY();
		for (FormattedCharSequence line : font.split(this.getMessage(), this.getWidth()).stream().limit(this.getHeight() / 10).toList()) {
			this.text(font, line, this.getX(), y, 0xFFE0E0E0);
			y += 10;
		}
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		this.defaultButtonNarrationText(output);
	}
}
