package dev.autoenchanter;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

final class SettingsScreen extends Screen {
	private static final int MAX_DELAY = 20;

	private final Screen parent;
	private final CompletableFuture<EnchantOdds> odds;
	private final Config config = Config.get();
	private int nextY;

	SettingsScreen(Screen parent, CompletableFuture<EnchantOdds> odds) {
		super(Component.translatable("autoenchanter.settings.title"));
		this.parent = parent;
		this.odds = odds;
	}

	@Override
	protected void init() {
		int titleWidth = this.font.width(this.title);
		this.addRenderableWidget(new StringWidget((this.width - titleWidth) / 2, 9, titleWidth, 9, this.title, this.font));
		this.nextY = 24;
		this.toggle("keep_max", this.config.keepMaxBooks, value -> this.config.keepMaxBooks = value);
		this.toggle("best_table_level", this.config.bestTableLevelCountsAsMax, value -> this.config.bestTableLevelCountsAsMax = value);
		this.toggle("count_owned", this.config.countOwnedBooks, value -> this.config.countOwnedBooks = value);
		this.toggle("disenchant", this.config.autoDisenchant, value -> this.config.autoDisenchant = value);
		this.toggle("cheap_rerolls", this.config.cheapRerolls, value -> this.config.cheapRerolls = value);
		this.toggle("torches", this.config.useTorches, value -> this.config.useTorches = value);
		this.toggle("move_torches", this.config.moveExistingTorches, value -> this.config.moveExistingTorches = value);
		this.toggle("remove_torches", this.config.removeTorchesWhenDone, value -> this.config.removeTorchesWhenDone = value);
		this.addRenderableWidget(new DelaySlider(this.columnLeft(), this.nextY, this.columnWidth()));

		this.addRenderableWidget(new EnchantListWidget(this.width / 2 + 4, 24, this.columnWidth(), this.height - 56,
			Component.translatable("autoenchanter.settings.always_keep"), this.odds, this.config.alwaysKeep, true, () -> { }));
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.onClose())
			.bounds(this.width / 2 - 75, this.height - 26, 150, 20).build());
	}

	private int columnWidth() {
		return Math.min(200, this.width / 2 - 12);
	}

	private int columnLeft() {
		return this.width / 2 - 4 - this.columnWidth();
	}

	private void toggle(String key, boolean value, Consumer<Boolean> setter) {
		String name = "autoenchanter.settings." + key;
		CycleButton<Boolean> button = CycleButton.onOffBuilder(value)
			.withTooltip(ignored -> Tooltip.create(Component.translatable(name + ".tooltip")))
			.create(this.columnLeft(), this.nextY, this.columnWidth(), 20, Component.translatable(name), (ignored, on) -> setter.accept(on));
		this.addRenderableWidget(button);
		this.nextY += 21;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void removed() {
		this.config.save();
	}

	@Override
	public void onClose() {
		this.minecraft.setScreen(this.parent);
	}

	private final class DelaySlider extends AbstractSliderButton {
		private DelaySlider(int x, int y, int width) {
			super(x, y, width, 20, Component.empty(), (SettingsScreen.this.config.actionDelay - 1) / (double) (MAX_DELAY - 1));
			this.updateMessage();
		}

		@Override
		protected void updateMessage() {
			this.setMessage(Component.translatable("autoenchanter.settings.delay", SettingsScreen.this.config.actionDelay));
		}

		@Override
		protected void applyValue() {
			SettingsScreen.this.config.actionDelay = 1 + (int) Math.round(this.value * (MAX_DELAY - 1));
		}
	}
}
