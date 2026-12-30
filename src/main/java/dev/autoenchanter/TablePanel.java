package dev.autoenchanter;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.network.chat.Component;

/** What the mod adds to the enchanting table: the book that opens its menu, a stop button, and how the run is going. */
final class TablePanel {
	private static final int TABLE_WIDTH = 176;
	private static final int TABLE_HEIGHT = 166;
	private static final int MARGIN = 4;

	private TablePanel() {
	}

	static void addTo(Minecraft mc, EnchantmentScreen screen, int screenWidth, int screenHeight) {
		CompletableFuture<EnchantOdds> odds = EnchantOdds.forWorld(mc.level.registryAccess());
		int right = (screenWidth - TABLE_WIDTH) / 2 - MARGIN;
		int top = (screenHeight - TABLE_HEIGHT) / 2;
		int width = Math.min(130, right - MARGIN);

		BookButton open = new BookButton(right - BookButton.SIZE, top, () -> mc.setScreen(new EnchanterScreen(screen, odds)));
		Button stop = Button.builder(Component.translatable("autoenchanter.panel.stop"), button -> Engine.INSTANCE.requestStop(mc))
			.bounds(right - 60, top, 60, 20).build();
		TextWidget status = new TextWidget(right - width, top + BookButton.SIZE + MARGIN, width, TABLE_HEIGHT - BookButton.SIZE - MARGIN);

		List<AbstractWidget> widgets = Compat.widgets(screen);
		widgets.add(open);
		widgets.add(stop);
		widgets.add(status);

		Runnable refresh = () -> {
			boolean running = Engine.INSTANCE.isRunning();
			open.visible = !running;
			stop.visible = running;
			Component last = Engine.INSTANCE.lastMessage();
			status.setMessage(running ? Component.translatable("autoenchanter.panel.rolled", Engine.INSTANCE.rolled())
				: last != null ? last : Component.empty());
		};
		refresh.run();
		ScreenEvents.afterTick(screen).register(ignored -> refresh.run());
	}
}
