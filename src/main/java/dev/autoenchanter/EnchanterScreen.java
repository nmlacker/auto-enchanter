package dev.autoenchanter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/** The mod's own menu, opened from the table: what to get, presets, and the start button. */
final class EnchanterScreen extends Screen {
	private static final int MARGIN = 8;
	private static final int TOP = 22;

	private final EnchantmentScreen table;
	private final CompletableFuture<EnchantOdds> odds;
	private final Config config = Config.get();
	private TextWidget status;
	private Button start;
	private Button clear;

	EnchanterScreen(EnchantmentScreen table, CompletableFuture<EnchantOdds> odds) {
		super(Component.translatable("autoenchanter.menu.title"));
		this.table = table;
		this.odds = odds;
	}

	@Override
	protected void init() {
		int titleWidth = this.font.width(this.title);
		this.addRenderableWidget(new StringWidget((this.width - titleWidth) / 2, 8, titleWidth, 9, this.title, this.font));

		int column = Math.min(220, (this.width - 3 * MARGIN) / 2);
		int left = (this.width - 2 * column - MARGIN) / 2;
		int listHeight = this.height - TOP - 54;
		this.addRenderableWidget(new EnchantListWidget(left, TOP, column, listHeight, Component.translatable("autoenchanter.menu.goals"),
			this.odds, this.config.goals, false, this::changed));
		this.addRenderableWidget(new PresetListWidget(left + column + MARGIN, TOP, column, listHeight, this.odds, this.config.goals, this::changed));
		this.status = this.addRenderableWidget(new TextWidget(left, this.height - 50, 2 * column + MARGIN, 20));

		int buttonWidth = (2 * column + MARGIN - 3 * 4) / 4;
		int y = this.height - 26;
		this.start = this.addRenderableWidget(Button.builder(Component.translatable("autoenchanter.menu.start"), button -> this.start())
			.bounds(left, y, buttonWidth, 20).build());
		this.clear = this.addRenderableWidget(Button.builder(Component.translatable("autoenchanter.menu.clear"), button -> {
			this.config.goals.clear();
			this.changed();
		}).bounds(left + buttonWidth + 4, y, buttonWidth, 20).build());
		this.addRenderableWidget(Button.builder(Component.translatable("autoenchanter.menu.settings"), button ->
			this.minecraft.setScreen(new SettingsScreen(this, this.odds))).bounds(left + 2 * (buttonWidth + 4), y, buttonWidth, 20).build());
		this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.onClose())
			.bounds(left + 3 * (buttonWidth + 4), y, buttonWidth, 20).build());
		this.refresh();
	}

	private void changed() {
		this.config.save();
		this.refresh();
	}

	@Override
	public void tick() {
		this.refresh();
	}

	private void refresh() {
		CompletableFuture<EnchantOdds.Gear> gear = this.gearOdds();
		boolean ready = this.odds.isDone() && (gear == null || gear.isDone());
		this.start.active = ready && !this.config.goals.isEmpty();
		this.clear.active = !this.config.goals.isEmpty();
		if (this.config.goals.isEmpty()) {
			this.status.setMessage(Component.translatable("autoenchanter.menu.pick"));
		} else if (!ready) {
			this.status.setMessage(Component.translatable("autoenchanter.menu.loading"));
		} else {
			this.status.setMessage(this.describeOdds(gear == null ? null : gear.join()));
		}
	}

	/** Odds for the tool or armor piece in the table, or null if there is none. */
	private @Nullable CompletableFuture<EnchantOdds.Gear> gearOdds() {
		ItemStack gear = Engine.gearIn(this.table.getMenu());
		return gear == null || this.config.goals.isEmpty() ? null
			: EnchantOdds.forGear(this.minecraft.level.registryAccess(), gear, this.config.goals);
	}

	private void start() {
		CompletableFuture<EnchantOdds.Gear> gear = this.gearOdds();
		this.minecraft.setScreen(this.table);
		Engine.INSTANCE.start(this.minecraft, this.odds.join(), gear == null ? null : gear.join());
	}

	private Map<String, Integer> oddsKey;
	private Component oddsText;

	private Component describeOdds(EnchantOdds.@Nullable Gear gear) {
		Map<String, Integer> rolled = new HashMap<>();
		this.config.goals.forEach((id, level) -> {
			EnchantOdds.Entry entry = this.odds.join().entry(id);
			if (gear == null && entry != null && this.config.countOwnedBooks && OwnedBooks.has(this.minecraft.player.getInventory(), entry, level)) {
				return;
			}
			rolled.put(id, entry != null && entry.fromTwoBooks(level) ? level - 1 : level);
		});
		if (rolled.isEmpty()) {
			return Component.translatable("autoenchanter.stop.all_owned");
		}
		if (gear == null && rolled.equals(this.oddsKey)) {
			return this.oddsText;
		}
		EnchantOdds.GoalOdds goals = gear != null ? gear.goals() : this.odds.join().forGoals(rolled);
		EnchantOdds.Reroll reroll = !this.config.cheapRerolls ? EnchantOdds.Reroll.BEST
			: gear != null ? EnchantOdds.Reroll.SPARE_BOOK : EnchantOdds.Reroll.CHEAP;
		EnchantOdds.Outlook best = EnchantOdds.Outlook.NONE;
		int bestShelves = 0;
		for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
			EnchantOdds.Outlook outlook = goals.outlook(shelves, Integer.MAX_VALUE, reroll);
			if (outlook.score() > best.score()) {
				best = outlook;
				bestShelves = shelves;
			}
		}
		String percent = String.format("%.1f", best.success() * 100);
		if (gear != null) {
			return best.success() <= 0 ? Component.translatable("autoenchanter.menu.gear_never")
				: Component.translatable("autoenchanter.menu.gear", Engine.gearIn(this.table.getMenu()).getHoverName(), percent);
		}
		this.oddsKey = Map.copyOf(rolled);
		this.oddsText = best.success() <= 0 ? Component.translatable("autoenchanter.menu.elsewhere")
			: Component.translatable("autoenchanter.menu.odds", percent, bestShelves);
		return this.oddsText;
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	@Override
	public void onClose() {
		this.minecraft.setScreen(this.table);
	}
}
