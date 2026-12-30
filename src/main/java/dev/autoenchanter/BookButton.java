package dev.autoenchanter;

import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** An Enchanted Book that opens the mod's menu. */
final class BookButton extends DrawnWidget {
	static final int SIZE = 22;

	private final ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
	private final Runnable onPress;

	BookButton(int x, int y, Runnable onPress) {
		super(x, y, SIZE, SIZE, Component.translatable("autoenchanter.menu.title"));
		this.onPress = onPress;
		this.setTooltip(Tooltip.create(this.getMessage()));
	}

	@Override
	protected void draw(int mouseX, int mouseY) {
		this.fill(this.getX(), this.getY(), this.getRight(), this.getBottom(), this.isHovered() && this.active ? 0xFF5A3F85 : 0xFF2A1F3D);
		this.outline(this.getX(), this.getY(), SIZE, SIZE, 0xFF9A78CC);
		this.item(this.book, this.getX() + 3, this.getY() + 3);
	}

	@Override
	public void onClick(MouseButtonEvent event, boolean doubleClick) {
		this.onPress.run();
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		this.defaultButtonNarrationText(output);
	}
}
