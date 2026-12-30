package dev.autoenchanter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.network.chat.Component;

/** The controls shown left of the enchanting table. */
final class TablePanel {
	private static final int TABLE_WIDTH = 176;
	private static final int MARGIN = 4;
	private static final int BUTTON_HEIGHT = 20;

	private TablePanel() {
	}

	static void addTo(Minecraft mc, EnchantmentScreen screen, int screenWidth, int screenHeight) {
		Config config = Config.get();
		CompletableFuture<EnchantOdds> odds = EnchantOdds.forWorld(mc.level.registryAccess());

		int width = Math.min(150, (screenWidth - TABLE_WIDTH) / 2 - 2 * MARGIN);
		int height = Math.min(220, screenHeight - 2 * MARGIN);
		int x = (screenWidth - TABLE_WIDTH) / 2 - MARGIN - width;
		int y = (screenHeight - height) / 2;
		int listHeight = height - 2 * (BUTTON_HEIGHT + 2);

		EnchantListWidget list = new EnchantListWidget(x, y, width, listHeight, Component.translatable("autoenchanter.panel.goals"), config.goals, false, config::save);
		list.setOdds(odds);
		list.setFooter(entries -> status(entries, config));

		Button toggle = Button.builder(Component.translatable("autoenchanter.panel.start"), button -> {
			if (Engine.INSTANCE.isRunning()) {
				Engine.INSTANCE.requestStop(mc);
			} else if (odds.isDone()) {
				Engine.INSTANCE.start(mc, odds.join());
			}
		}).bounds(x, y + listHeight + 2, width, BUTTON_HEIGHT).build();
		Button settings = Button.builder(Component.translatable("autoenchanter.panel.settings"), button -> mc.setScreen(new SettingsScreen(screen, odds)))
			.bounds(x, y + listHeight + 4 + BUTTON_HEIGHT, width, BUTTON_HEIGHT).build();

		List<AbstractWidget> widgets = Compat.widgets(screen);
		widgets.add(list);
		widgets.add(toggle);
		widgets.add(settings);

		// Container screens do not pass scrolling on to their widgets.
		ScreenMouseEvents.allowMouseScroll(screen).register((ignored, mouseX, mouseY, scrollX, scrollY) ->
			!(list.isMouseOver(mouseX, mouseY) && list.mouseScrolled(mouseX, mouseY, scrollX, scrollY)));

		Runnable refresh = () -> {
			boolean running = Engine.INSTANCE.isRunning();
			toggle.setMessage(Component.translatable(running ? "autoenchanter.panel.stop" : "autoenchanter.panel.start"));
			toggle.active = running || odds.isDone() && !config.goals.isEmpty();
			settings.active = !running;
			list.active = !running;
		};
		refresh.run();
		ScreenEvents.afterTick(screen).register(ignored -> refresh.run());
	}

	private static Component status(EnchantOdds odds, Config config) {
		if (Engine.INSTANCE.isRunning()) {
			return Component.translatable("autoenchanter.panel.rolled", Engine.INSTANCE.rolled());
		}
		if (config.goals.isEmpty()) {
			return Component.translatable("autoenchanter.panel.pick");
		}
		EnchantOdds.GoalOdds goals = odds.forGoals(Map.copyOf(config.goals));
		EnchantOdds.Outlook best = EnchantOdds.Outlook.NONE;
		int bestShelves = 0;
		for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
			EnchantOdds.Outlook outlook = goals.outlook(shelves, Integer.MAX_VALUE, config.cheapRerolls);
			if (outlook.score() > best.score()) {
				best = outlook;
				bestShelves = shelves;
			}
		}
		if (best.success() <= 0) {
			return Component.translatable("autoenchanter.panel.elsewhere");
		}
		return Component.translatable("autoenchanter.panel.odds", bestShelves, String.format("%.1f", best.success() * 100));
	}
}
