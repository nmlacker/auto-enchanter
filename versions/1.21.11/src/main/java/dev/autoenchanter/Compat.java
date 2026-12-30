package dev.autoenchanter;

import java.util.List;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;

/** Calls that are named differently in other game versions. */
final class Compat {
	private Compat() {
	}

	static void say(LocalPlayer player, Component message) {
		player.displayClientMessage(message, false);
	}

	static void shiftClick(Minecraft mc, AbstractContainerMenu menu, int slot) {
		mc.gameMode.handleInventoryMouseClick(menu.containerId, slot, 0, ClickType.QUICK_MOVE, mc.player);
	}

	static void click(Minecraft mc, AbstractContainerMenu menu, int slot) {
		mc.gameMode.handleInventoryMouseClick(menu.containerId, slot, 0, ClickType.PICKUP, mc.player);
	}

	static void swapWithHotbar(Minecraft mc, AbstractContainerMenu menu, int slot, int hotbarSlot) {
		mc.gameMode.handleInventoryMouseClick(menu.containerId, slot, hotbarSlot, ClickType.SWAP, mc.player);
	}

	static List<AbstractWidget> widgets(Screen screen) {
		return Screens.getButtons(screen);
	}
}
