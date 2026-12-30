package dev.autoenchanter;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.client.gui.screens.inventory.GrindstoneScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/** Runs the enchanting loop, one small action at a time, from the client tick. */
public final class Engine {
	public static final Engine INSTANCE = new Engine();

	private static final int TIMEOUT = 100;
	/** Ticks to give the server for one item at the grindstone, and how often to start over. */
	private static final int GRIND_WAIT = 20;
	private static final int GRIND_RETRIES = 5;
	private static final int MAX_EDIT_ATTEMPTS = 3;
	/** Move torches only when that makes rolls this much better. */
	private static final double WORTH_MOVING = 1.25;
	/** Settle for this share of the best score if it takes fewer torches. */
	private static final double NEARLY_BEST = 0.9;
	/** Below this share of the odds a high-level player would have, stop instead of wasting levels. */
	private static final double POOR_ODDS = 0.05;

	private enum Phase { IDLE, OPEN_TABLE, LOAD, DECIDE, RESULT, TORCHES, OPEN_GRINDSTONE, GRIND, COLLECT_XP, OPEN_ANVIL, COMBINE }

	/** How a run is going to end, once the leftovers are cleaned up. */
	private record Ending(Component message, boolean success) {
	}

	/** Two books of the table's best level that make the wanted one. */
	private static final class Combo {
		private final EnchantOdds.Entry entry;
		private final int level;
		private final List<ItemStack> parts = new ArrayList<>();

		private Combo(EnchantOdds.Entry entry, int level) {
			this.entry = entry;
			this.level = level;
		}
	}

	private Phase phase = Phase.IDLE;
	private int cooldown;
	private int waited;

	private ClientLevel level;
	private BlockPos table;
	private BlockPos grindstone;
	private BlockPos anvil;
	private EnchantOdds odds;
	private final Map<String, Integer> remaining = new HashMap<>();
	/** Goals a table cannot make, to remind the player of at the end. */
	private final List<Component> elsewhere = new ArrayList<>();
	private EnchantOdds.GoalOdds goalOdds;
	private final List<Combo> combos = new ArrayList<>();
	private boolean combineFailed;

	/** The tool or armor piece being rolled, exactly as it is now, or null when rolling books. */
	private @Nullable ItemStack gear;
	/** The gear got enchantments that do not match the goals, so it has to go through the grindstone. */
	private boolean gearNeedsReset;
	private boolean resettingGear;
	/** The next roll enchants a plain book, only to change the offers for the gear. */
	private boolean rerollWithBook;

	private final List<ItemStack> misses = new ArrayList<>();
	/** What the mod put in the grindstone. */
	private @Nullable ItemStack grinding;
	private int grindRetries;
	private boolean grindstoneFailed;
	private int rolled;
	private int kept;
	private int recycled;
	private boolean torchHintShown;
	private @Nullable Ending ending;
	/** Why the last run stopped, for the table screen, which hides the chat. */
	private @Nullable Component lastMessage;

	private final Set<BlockPos> ownTorches = new HashSet<>();
	private final Deque<TorchPlanner.Edit> edits = new ArrayDeque<>();
	private List<TorchPlanner.Edit> planned = List.of();
	private boolean aimed;
	private int editAttempts;
	private int swappedSlot = -1;
	private int selectedBefore = -1;
	private float yawBefore;
	private float pitchBefore;

	private int lastXp;
	private int xpStableTicks;

	private Engine() {
	}

	public boolean isRunning() {
		return this.phase != Phase.IDLE;
	}

	public int rolled() {
		return this.rolled;
	}

	public @Nullable Component lastMessage() {
		return this.lastMessage;
	}

	public Set<BlockPos> ownTorches() {
		return this.ownTorches;
	}

	/** Called when the player right-clicks an enchanting table. */
	public void tableUsed(BlockPos pos) {
		if (!this.isRunning()) {
			this.table = pos.immutable();
			this.lastMessage = null;
		}
	}

	public @Nullable BlockPos table() {
		return this.table;
	}

	/** The unenchanted tool or armor piece lying in the table, or null. */
	public static @Nullable ItemStack gearIn(EnchantmentMenu menu) {
		ItemStack input = menu.getSlot(0).getItem();
		return input.isEmpty() || input.is(Items.BOOK) || !input.isEnchantable() ? null : input;
	}

	/** @param gearOdds odds for the gear lying in the table, or null to roll books */
	public void start(Minecraft mc, EnchantOdds odds, EnchantOdds.@Nullable Gear gearOdds) {
		LocalPlayer player = mc.player;
		if (this.isRunning() || player == null || mc.level == null) {
			return;
		}
		if (this.table == null || !mc.level.getBlockState(this.table).is(Blocks.ENCHANTING_TABLE) || !inReach(player, this.table)) {
			say(player, Component.translatable("autoenchanter.stop.no_table"), ChatFormatting.RED);
			return;
		}
		this.level = this.level == mc.level ? this.level : this.changeLevel(mc.level);
		this.grindstone = this.findBlock(player, state -> state.is(Blocks.GRINDSTONE));
		this.remaining.clear();
		this.elsewhere.clear();
		this.combos.clear();
		this.gear = null;
		if (gearOdds != null) {
			if (!this.prepareGear(player, gearOdds)) {
				return;
			}
		} else if (!this.prepareBooks(player, odds)) {
			return;
		}

		this.odds = odds;
		this.goalOdds = gearOdds != null ? gearOdds.goals() : odds.forGoals(this.remaining);
		// Misses an earlier run could not grind are still due, unless the player wants them now.
		this.misses.removeIf(book -> EnchantmentHelper.getEnchantmentsForCrafting(book).entrySet().stream()
			.anyMatch(entry -> atLeast(Config.get().goals, entry.getKey(), entry.getIntValue())
				|| atLeast(this.remaining, entry.getKey(), entry.getIntValue())
				|| this.combos.stream().anyMatch(combo -> combo.entry.holder.equals(entry.getKey()) && entry.getIntValue() >= combo.level - 1)
				|| this.isWorthKeeping(entry.getKey(), entry.getIntValue())));
		this.grindstoneFailed = false;
		this.grinding = null;
		this.grindRetries = 0;
		this.rolled = 0;
		this.kept = 0;
		this.recycled = 0;
		this.torchHintShown = false;
		this.ending = null;
		this.edits.clear();
		this.editAttempts = 0;
		this.swappedSlot = -1;
		this.gearNeedsReset = false;
		this.resettingGear = false;
		this.rerollWithBook = false;
		this.combineFailed = false;
		this.lastMessage = null;
		this.selectedBefore = player.getInventory().getSelectedSlot();
		this.yawBefore = player.getYRot();
		this.pitchBefore = player.getXRot();
		this.enter(Phase.LOAD);
		if (gearOdds == null && this.remaining.isEmpty()) {
			this.finishDone(mc); // Nothing to roll, only books to combine.
		}
	}

	private void finishDone(Minecraft mc) {
		this.finish(mc, new Ending(this.elsewhere.isEmpty() ? Component.translatable("autoenchanter.stop.done")
			: Component.translatable("autoenchanter.stop.done_table", ComponentUtils.formatList(this.elsewhere, Component.literal(", "))), true));
	}

	private ClientLevel changeLevel(ClientLevel next) {
		this.ownTorches.clear();
		this.misses.clear();
		return next;
	}

	private boolean prepareBooks(LocalPlayer player, EnchantOdds odds) {
		boolean countOwned = Config.get().countOwnedBooks;
		List<Component> owned = new ArrayList<>();
		boolean tableCannotMakeSome = false;
		for (Map.Entry<String, Integer> goal : Config.get().goals.entrySet()) {
			EnchantOdds.Entry entry = odds.entry(goal.getKey());
			if (entry == null) {
				continue;
			}
			int wanted = Math.min(goal.getValue(), entry.maxLevel);
			if (countOwned && OwnedBooks.has(player.getInventory(), entry, wanted)) {
				owned.add(name(entry, wanted));
			} else if (entry.bestTableLevel >= wanted) {
				this.remaining.put(entry.id, wanted);
			} else if (entry.fromTwoBooks(wanted)) {
				Combo combo = new Combo(entry, wanted);
				this.combos.add(combo);
				if (countOwned) {
					combo.parts.addAll(OwnedBooks.halves(player.getInventory(), entry, wanted - 1));
				}
				if (!combo.parts.isEmpty()) {
					say(player, Component.translatable("autoenchanter.owned_halves", combo.parts.size(), name(entry, wanted - 1), name(entry, wanted)),
						ChatFormatting.AQUA);
				}
				if (combo.parts.size() < 2) {
					this.remaining.put(entry.id, wanted - 1);
				}
			} else {
				tableCannotMakeSome = true;
				this.elsewhere.add(name(entry, wanted));
				say(player, BookSources.title(entry, wanted), ChatFormatting.GOLD);
				BookSources.of(entry, wanted).forEach(source -> Compat.say(player, source));
			}
		}
		if (!owned.isEmpty()) {
			say(player, Component.translatable("autoenchanter.owned", ComponentUtils.formatList(owned, Component.literal(", "))), ChatFormatting.AQUA);
		}
		if (this.readyCombo() != null) {
			return true;
		}
		if (this.remaining.isEmpty() && tableCannotMakeSome) {
			// Nothing to roll: close the table so the chat can be read.
			player.closeContainer();
			return false;
		}
		if (this.remaining.isEmpty() && !owned.isEmpty()) {
			this.lastMessage = Component.translatable("autoenchanter.stop.all_owned").withStyle(ChatFormatting.GREEN);
			say(player, this.lastMessage, ChatFormatting.GREEN);
			return false;
		}
		if (this.remaining.isEmpty()) {
			say(player, Component.translatable("autoenchanter.stop.no_goal"), ChatFormatting.RED);
			return false;
		}
		return true;
	}

	private boolean prepareGear(LocalPlayer player, EnchantOdds.Gear gearOdds) {
		ItemStack item = gearIn((EnchantmentMenu) player.containerMenu).copy();
		for (Map.Entry<String, Integer> goal : Config.get().goals.entrySet()) {
			EnchantOdds.Entry entry = gearOdds.table().entry(goal.getKey());
			if (entry == null) {
				continue;
			}
			if (entry.bestTableLevel < goal.getValue()) {
				Component name = name(entry, Math.min(goal.getValue(), entry.maxLevel));
				say(player, entry.bestTableLevel > 0
					? Component.translatable("autoenchanter.stop.gear_level", name, item.getHoverName(), name(entry, entry.bestTableLevel))
					: Component.translatable("autoenchanter.stop.gear_never", name, item.getHoverName()), ChatFormatting.RED);
				player.closeContainer();
				return false;
			}
			this.remaining.put(entry.id, goal.getValue());
		}
		String problem = this.remaining.isEmpty() ? "no_goal" : !gearOdds.goals().possible() ? "gear_conflict"
			: this.grindstone == null ? "gear_grindstone" : null;
		if (problem != null) {
			say(player, Component.translatable("autoenchanter.stop." + problem, item.getHoverName()), ChatFormatting.RED);
			player.closeContainer();
			return false;
		}
		this.gear = item;
		return true;
	}

	/** Stop button: tidy up the torches, then stop. */
	public void requestStop(Minecraft mc) {
		if (this.isRunning() && this.ending == null) {
			this.combos.clear(); // Combining costs levels, so leave that to the player.
			this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.user"), false));
		}
	}

	public void tick(Minecraft mc) {
		if (!this.isRunning()) {
			return;
		}
		LocalPlayer player = mc.player;
		if (player == null || mc.level != this.level) {
			this.phase = Phase.IDLE;
			return;
		}
		if (!player.isAlive() || player.hurtTime > 0) {
			this.abort(mc, Component.translatable("autoenchanter.stop.hurt"));
			return;
		}
		if (this.cooldown > 0) {
			this.cooldown--;
			return;
		}

		switch (this.phase) {
			case LOAD, DECIDE, RESULT -> {
				if (mc.screen instanceof EnchantmentScreen screen) {
					switch (this.phase) {
						case LOAD -> this.load(mc, player, screen.getMenu());
						case DECIDE -> this.decide(mc, player, screen.getMenu());
						default -> this.takeResult(mc, player, screen.getMenu());
					}
				} else if (mc.screen == null) {
					this.abort(mc, Component.translatable("autoenchanter.stop.closed"));
				}
			}
			case GRIND -> {
				if (mc.screen instanceof GrindstoneScreen screen) {
					this.grind(mc, player, screen.getMenu());
				} else if (mc.screen == null) {
					this.abort(mc, Component.translatable("autoenchanter.stop.closed"));
				}
			}
			case COMBINE -> {
				if (mc.screen instanceof AnvilScreen screen) {
					this.combine(mc, player, screen.getMenu());
				} else if (mc.screen == null && ++this.waited > 5) {
					if (this.level.getBlockState(this.anvil).is(BlockTags.ANVIL)) {
						this.abort(mc, Component.translatable("autoenchanter.stop.closed"));
					} else {
						this.cleanUp(mc, player); // The anvil broke: use another one, if there is any.
					}
				}
			}
			case OPEN_TABLE, OPEN_GRINDSTONE, OPEN_ANVIL -> this.open(mc, player);
			case TORCHES, COLLECT_XP -> {
				if (mc.screen != null) {
					return; // Paused until the player closes their screen.
				}
				if (this.walkedAway(mc, player)) {
					return;
				}
				if (this.phase == Phase.TORCHES) {
					this.editTorches(mc, player);
				} else {
					this.collectXp(mc, player);
				}
			}
			default -> {
			}
		}
	}

	private void enter(Phase next) {
		this.phase = next;
		this.waited = 0;
		this.aimed = false;
		this.pause();
	}

	private void pause() {
		this.cooldown = Config.get().actionDelay;
	}

	/** Counts ticks spent waiting for the server; true once it took too long. */
	private boolean timedOut() {
		return ++this.waited > TIMEOUT;
	}

	// ---- At the table ----

	private void load(Minecraft mc, LocalPlayer player, EnchantmentMenu menu) {
		if (this.timedOut()) {
			this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.timeout"), false));
			return;
		}
		ItemStack input = menu.getSlot(0).getItem();
		boolean loadGear = this.gear != null && !this.rerollWithBook;
		if (!input.isEmpty() && !(loadGear ? ItemStack.isSameItemSameComponents(input, this.gear) : isPlainBook(input))) {
			this.shiftClick(mc, player, menu, 0);
			if (menu.getSlot(0).hasItem()) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.full"));
			}
			return;
		}

		if (!player.hasInfiniteMaterials() && menu.getGoldCount() < EnchantOdds.BUTTONS) {
			if (this.topUpLapis(mc, player, menu)) {
				return;
			}
			if (menu.getGoldCount() == 0) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.lapis"), false));
				return;
			}
		}

		if (input.isEmpty() && loadGear) {
			int slot = findSlot(menu, 2, stack -> ItemStack.isSameItemSameComponents(stack, this.gear));
			if (slot < 0) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.gear_missing"), false));
				return;
			}
			if (!hasRoom(player, menu, 0)) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.full"));
				return;
			}
			this.shiftClick(mc, player, menu, slot);
		} else if (!input.isEmpty()) {
			if (!hasRoom(player, menu, 0)) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.full"));
				return;
			}
		} else {
			int book = findSupply(player, menu, Engine::isPlainBook);
			if (book < 0) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.books"));
				return;
			}
			// The finished book needs a slot of its own.
			if (!hasRoom(player, menu, menu.getSlot(book).getItem().getCount() > 1 ? 1 : 0)) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.full"));
				return;
			}
			this.shiftClick(mc, player, menu, book);
		}
		this.enter(Phase.DECIDE);
	}

	/**
	 * Whether everything in the table still fits in the inventory with some slots to spare. Leaving the table hands its contents
	 * back, and the game drops on the ground what does not fit.
	 */
	private static boolean hasRoom(LocalPlayer player, EnchantmentMenu menu, int spare) {
		long free = player.getInventory().getNonEquipmentItems().stream().filter(ItemStack::isEmpty).count();
		if (menu.getSlot(0).hasItem()) {
			free--; // Once enchanted it stacks with nothing.
		}
		ItemStack lapis = menu.getSlot(1).getItem();
		int merges = player.getInventory().getNonEquipmentItems().stream().filter(other -> ItemStack.isSameItemSameComponents(lapis, other))
			.mapToInt(other -> other.getMaxStackSize() - other.getCount()).sum();
		if (!lapis.isEmpty() && merges < lapis.getCount()) {
			free--;
		}
		return free >= spare;
	}

	/** Moves more lapis into the table. Returns false when that is not possible, so that the run never waits for it. */
	private boolean topUpLapis(Minecraft mc, LocalPlayer player, EnchantmentMenu menu) {
		ItemStack inTable = menu.getSlot(1).getItem().copy();
		int best = -1;
		boolean bestMerges = false;
		for (int slot = 2; slot < menu.slots.size(); slot++) {
			ItemStack stack = menu.getSlot(slot).getItem();
			if (!stack.is(Items.LAPIS_LAZULI) || isLocked(player, menu.getSlot(slot))) {
				continue;
			}
			// Renamed lapis, for example, does not stack with ordinary lapis. It can still replace a smaller stack.
			boolean merges = inTable.isEmpty() || ItemStack.isSameItemSameComponents(stack, inTable);
			if (!merges && stack.getCount() <= inTable.getCount()) {
				continue;
			}
			if (best < 0 || merges && !bestMerges || merges == bestMerges && stack.getCount() > menu.getSlot(best).getItem().getCount()) {
				best = slot;
				bestMerges = merges;
			}
		}
		if (best < 0) {
			return false;
		}
		this.shiftClick(mc, player, menu, bestMerges ? best : 1);
		return !ItemStack.matches(inTable, menu.getSlot(1).getItem());
	}

	private void decide(Minecraft mc, LocalPlayer player, EnchantmentMenu menu) {
		if (menu.costs[0] <= 0) {
			if (this.timedOut()) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.timeout"), false));
			}
			return;
		}

		boolean free = player.hasInfiniteMaterials();
		int xpLevel = free ? Integer.MAX_VALUE : player.experienceLevel;
		int lapis = free ? Integer.MAX_VALUE : menu.getGoldCount();

		if (this.rerollWithBook) {
			if (affordable(menu, 0, xpLevel)) {
				this.press(mc, menu, 0);
			} else {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.levels", menu.costs[0], xpLevel));
			}
			return;
		}

		boolean shownButNoLapis = false;
		for (int button = 0; button < EnchantOdds.BUTTONS; button++) {
			if (this.showsGoal(menu, button) && affordable(menu, button, xpLevel)) {
				if (lapis > button) {
					this.press(mc, menu, button);
					return;
				}
				shownButNoLapis = true;
			}
		}
		if (shownButNoLapis) {
			// Rerolling now would throw away an offer that is known to be good.
			this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.lapis_offer"), false));
			return;
		}

		Config config = Config.get();
		boolean spareBook = this.gear != null && findSupply(player, menu, Engine::isPlainBook) >= 0;
		EnchantOdds.Reroll reroll = !config.cheapRerolls ? EnchantOdds.Reroll.BEST
			: spareBook || this.gear != null && this.canGrind(player) ? EnchantOdds.Reroll.SPARE_BOOK : EnchantOdds.Reroll.CHEAP;
		int torches = countTorches(player);
		TorchPlanner planner = new TorchPlanner(player, this.level, this.table, this.ownTorches, torches, config);
		EnchantOdds.Outlook here = this.goalOdds.outlook(planner.currentShelves, xpLevel, reroll);
		EnchantOdds.Outlook best = here;
		EnchantOdds.Outlook ideal = EnchantOdds.Outlook.NONE;
		int bestShelves = planner.currentShelves;
		for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
			if (!planner.canReach(shelves)) {
				continue;
			}
			EnchantOdds.Outlook outlook = this.goalOdds.outlook(shelves, xpLevel, reroll);
			if (outlook.score() > best.score()) {
				best = outlook;
				bestShelves = shelves;
			}
			EnchantOdds.Outlook unlimited = this.goalOdds.outlook(shelves, Integer.MAX_VALUE, reroll);
			if (unlimited.score() > ideal.score()) {
				ideal = unlimited;
			}
		}

		if (ideal.score() <= 0) {
			this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.shelves", planner.currentShelves, this.shelvesNeeded()), false));
			return;
		}
		if (best.score() < ideal.score() * POOR_ODDS) {
			this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.levels", this.levelNeeded(planner, ideal.score(), reroll), xpLevel));
			return;
		}

		if (config.useTorches && !this.torchHintShown) {
			this.hintMissingTorches(player, xpLevel, torches, best.score(), reroll);
		}
		if (bestShelves != planner.currentShelves && best.score() > here.score() * WORTH_MOVING) {
			int target = bestShelves;
			for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
				if (planner.canReach(shelves) && planner.changesFor(shelves) < planner.changesFor(target)
					&& this.goalOdds.outlook(shelves, xpLevel, reroll).score() >= best.score() * NEARLY_BEST) {
					target = shelves;
				}
			}
			this.beginEdits(mc, planner.editsFor(target));
			return;
		}

		if (reroll == EnchantOdds.Reroll.SPARE_BOOK) {
			if (spareBook) {
				this.rerollWithBook = true;
				this.enter(Phase.LOAD);
			} else {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.books")); // Turns misses back into books.
			}
			return;
		}
		for (int button = here.rerollButton(); button >= 0; button--) {
			if (affordable(menu, button, xpLevel) && lapis > button) {
				this.press(mc, menu, button);
				return;
			}
		}
		this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.levels", menu.costs[0], xpLevel));
	}

	private void hintMissingTorches(LocalPlayer player, int xpLevel, int torches, double score, EnchantOdds.Reroll reroll) {
		Config config = Config.get();
		TorchPlanner unlimited = new TorchPlanner(player, this.level, this.table, this.ownTorches, Integer.MAX_VALUE, config);
		int wanted = -1;
		double wantedScore = score * WORTH_MOVING;
		for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
			double candidate = unlimited.canReach(shelves) ? this.goalOdds.outlook(shelves, xpLevel, reroll).score() : 0;
			if (candidate > wantedScore) {
				wantedScore = candidate;
				wanted = shelves;
			}
		}
		if (wanted >= 0) {
			this.torchHintShown = true;
			long needed = unlimited.editsFor(wanted).stream().filter(TorchPlanner.Edit::place).count();
			say(player, Component.translatable("autoenchanter.hint.torches", needed, torches), ChatFormatting.YELLOW);
		}
	}

	private int shelvesNeeded() {
		for (int shelves = 0; shelves < EnchantOdds.MAX_SHELVES; shelves++) {
			if (this.goalOdds.outlook(shelves, Integer.MAX_VALUE, EnchantOdds.Reroll.CHEAP).score() > 0) {
				return shelves;
			}
		}
		return EnchantOdds.MAX_SHELVES;
	}

	private int levelNeeded(TorchPlanner planner, double idealScore, EnchantOdds.Reroll reroll) {
		for (int xpLevel = 1; xpLevel < 100; xpLevel++) {
			for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
				if (planner.canReach(shelves)
					&& this.goalOdds.outlook(shelves, xpLevel, reroll).score() >= idealScore * POOR_ODDS) {
					return xpLevel;
				}
			}
		}
		return 100;
	}

	private boolean showsGoal(EnchantmentMenu menu, int button) {
		IdMap<Holder<Enchantment>> ids = this.level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).asHolderIdMap();
		Holder<Enchantment> shown = menu.enchantClue[button] < 0 ? null : ids.byId(menu.enchantClue[button]);
		return shown != null && atLeast(this.remaining, shown, menu.levelClue[button]);
	}

	private static boolean affordable(EnchantmentMenu menu, int button, int xpLevel) {
		return menu.costs[button] > 0 && xpLevel >= menu.costs[button] && xpLevel > button;
	}

	private void press(Minecraft mc, EnchantmentMenu menu, int button) {
		mc.gameMode.handleInventoryButtonClick(menu.containerId, button);
		this.enter(Phase.RESULT);
	}

	private void takeResult(Minecraft mc, LocalPlayer player, EnchantmentMenu menu) {
		ItemStack result = menu.getSlot(0).getItem().copy();
		boolean isGear = this.gear != null && !this.rerollWithBook;
		if (isGear ? !EnchantmentHelper.hasAnyEnchantments(result) : !result.is(Items.ENCHANTED_BOOK)) {
			if (this.timedOut()) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.timeout"), false));
			}
			return;
		}

		this.shiftClick(mc, player, menu, 0);
		this.rolled++;
		if (isGear) {
			this.takeGear(mc, player, result);
			return;
		}

		boolean foundGoal = false;
		boolean worthKeeping = false;
		for (Object2IntMap.Entry<Holder<Enchantment>> entry : EnchantmentHelper.getEnchantmentsForCrafting(result).entrySet()) {
			if (this.gear == null && atLeast(this.remaining, entry.getKey(), entry.getIntValue())) {
				foundGoal = true;
				this.countGoal(id(entry.getKey()), result);
			}
			worthKeeping |= this.isWorthKeeping(entry.getKey(), entry.getIntValue());
		}

		if (foundGoal) {
			this.kept++;
			say(player, Component.translatable("autoenchanter.found", describe(result)), ChatFormatting.GREEN);
			if (this.remaining.isEmpty()) {
				this.finishDone(mc);
				return;
			}
			this.goalOdds = this.odds.forGoals(this.remaining);
		} else if (worthKeeping) {
			this.kept++;
			say(player, Component.translatable("autoenchanter.kept", describe(result)), ChatFormatting.AQUA);
		} else {
			this.misses.add(result);
		}
		this.rerollWithBook = false;
		this.enter(Phase.LOAD);
	}

	private void countGoal(String id, ItemStack book) {
		for (Combo combo : this.combos) {
			if (combo.entry.id.equals(id)) {
				combo.parts.add(book);
				if (combo.parts.size() < 2) {
					return; // One more of the same.
				}
			}
		}
		this.remaining.remove(id);
	}

	private void takeGear(Minecraft mc, LocalPlayer player, ItemStack result) {
		this.gear = result;
		int matches = 0;
		for (Object2IntMap.Entry<Holder<Enchantment>> entry : EnchantmentHelper.getEnchantmentsForCrafting(result).entrySet()) {
			if (atLeast(this.remaining, entry.getKey(), entry.getIntValue())) {
				matches++;
			}
		}
		if (matches == this.remaining.size()) {
			this.kept++;
			this.remaining.clear();
			say(player, Component.translatable("autoenchanter.found", describe(result)), ChatFormatting.GREEN);
			this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.gear_done", result.getHoverName()), true));
			return;
		}
		this.gearNeedsReset = true;
		player.closeContainer();
		this.enter(Phase.OPEN_GRINDSTONE);
	}

	private boolean isWorthKeeping(Holder<Enchantment> enchantment, int level) {
		return this.isWorthKeeping(this.odds, enchantment, level);
	}

	boolean isWorthKeeping(EnchantOdds odds, Holder<Enchantment> enchantment, int level) {
		Config config = Config.get();
		if (atLeast(config.alwaysKeep, enchantment, level)) {
			return true;
		}
		if (!config.keepMaxBooks) {
			return false;
		}
		int max = enchantment.value().getMaxLevel();
		EnchantOdds.Entry entry = odds.entry(id(enchantment));
		// One level below the top is only worth it when a table cannot reach the top and two such books can.
		return level >= max || config.bestTableLevelCountsAsMax && level == max - 1 && entry != null && entry.fromTwoBooks(max);
	}

	// ---- Torches ----

	private void beginEdits(Minecraft mc, List<TorchPlanner.Edit> plan) {
		mc.player.closeContainer();
		this.planned = plan;
		this.edits.clear();
		// Removing first frees up torches to place.
		plan.stream().filter(edit -> !edit.place()).forEach(this.edits::add);
		plan.stream().filter(TorchPlanner.Edit::place).forEach(this.edits::add);
		this.enter(Phase.TORCHES);
	}

	private boolean isDone(TorchPlanner.Edit edit) {
		return TorchPlanner.isTorch(this.level.getBlockState(edit.pos())) == edit.place();
	}

	private void editTorches(Minecraft mc, LocalPlayer player) {
		TorchPlanner.Edit edit = this.edits.peek();
		if (edit == null) {
			this.checkEdits(mc, player);
			return;
		}
		if (this.isDone(edit)) {
			this.edits.remove();
			return;
		}

		BlockHitResult hit = edit.place() ? TorchPlanner.placement(player, this.level, edit.pos()) : null;
		if (edit.place() && (hit == null || !this.holdTorch(mc, player))) {
			this.edits.remove(); // checkEdits notices that it is missing.
			return;
		}
		if (!this.aimed) {
			player.lookAt(EntityAnchorArgument.Anchor.EYES, hit != null ? hit.getLocation() : edit.pos().getCenter());
			this.aimed = true;
			this.pause();
			return;
		}

		if (hit != null) {
			this.ownTorches.add(edit.pos().immutable());
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
		} else {
			mc.gameMode.startDestroyBlock(edit.pos(), Direction.UP);
			mc.gameMode.stopDestroyBlock();
		}
		player.swing(InteractionHand.MAIN_HAND);
		this.aimed = false;
		this.edits.remove();
		this.pause();
	}

	/** The server may undo a change (e.g. in a protected area), so look again after it had time to answer. */
	private void checkEdits(Minecraft mc, LocalPlayer player) {
		if (++this.waited < 10) {
			return;
		}
		this.ownTorches.removeIf(pos -> !TorchPlanner.isTorch(this.level.getBlockState(pos)));
		List<TorchPlanner.Edit> failed = this.planned.stream().filter(edit -> !this.isDone(edit)).toList();
		if (!failed.isEmpty() && ++this.editAttempts < MAX_EDIT_ATTEMPTS) {
			this.edits.addAll(failed);
			this.waited = 0;
			return;
		}
		this.restoreHand(mc, player);
		if (failed.isEmpty()) {
			this.editAttempts = 0;
		} else if (this.ending == null) {
			this.ending = new Ending(Component.translatable("autoenchanter.stop.torches"), false);
		}
		if (this.ending != null) {
			this.cleanUp(mc, player);
		} else {
			this.enter(Phase.OPEN_TABLE);
		}
	}

	private boolean holdTorch(Minecraft mc, LocalPlayer player) {
		Inventory inventory = player.getInventory();
		if (TorchPlanner.isTorch(inventory.getSelectedItem())) {
			return true;
		}
		for (int slot = 0; slot < Inventory.getSelectionSize(); slot++) {
			if (TorchPlanner.isTorch(inventory.getItem(slot))) {
				inventory.setSelectedSlot(slot);
				return true;
			}
		}
		for (int slot = Inventory.getSelectionSize(); slot < Inventory.INVENTORY_SIZE; slot++) {
			if (TorchPlanner.isTorch(inventory.getItem(slot))) {
				this.restoreHand(mc, player);
				this.swapWithHand(mc, player, slot);
				this.swappedSlot = slot;
				return true;
			}
		}
		return false;
	}

	/** Main inventory slots have the same number in the player's own menu. */
	private void swapWithHand(Minecraft mc, LocalPlayer player, int slot) {
		Compat.swapWithHotbar(mc, player.inventoryMenu, slot, player.getInventory().getSelectedSlot());
	}

	private void restoreHand(Minecraft mc, LocalPlayer player) {
		if (this.swappedSlot >= 0 && player.containerMenu == player.inventoryMenu) {
			this.swapWithHand(mc, player, this.swappedSlot);
			this.swappedSlot = -1;
		}
		if (this.selectedBefore >= 0) {
			player.getInventory().setSelectedSlot(this.selectedBefore);
		}
	}

	private static int countTorches(LocalPlayer player) {
		return player.getInventory().getNonEquipmentItems().stream().filter(TorchPlanner::isTorch).mapToInt(ItemStack::getCount).sum();
	}

	// ---- Grindstone ----

	private @Nullable BlockPos findBlock(LocalPlayer player, Predicate<BlockState> filter) {
		BlockPos nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		int range = (int) Math.ceil(player.blockInteractionRange()) + 1;
		BlockPos eyes = BlockPos.containing(player.getEyePosition());
		for (BlockPos pos : BlockPos.betweenClosed(eyes.offset(-range, -range, -range), eyes.offset(range, range, range))) {
			double distance = pos.distToCenterSqr(player.getEyePosition());
			if (distance < nearestDistance && inReach(player, pos) && filter.test(this.level.getBlockState(pos))) {
				nearest = pos.immutable();
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	private boolean canGrind(LocalPlayer player) {
		return !this.grindstoneFailed && (this.gearNeedsReset || Config.get().autoDisenchant && !this.misses.isEmpty()) && this.grindstone != null && inReach(player, this.grindstone)
			&& this.level.getBlockState(this.grindstone).is(Blocks.GRINDSTONE);
	}

	/** Recycling misses gives back books, inventory space and some experience, so try that before giving up. */
	private void finishOrGrind(Minecraft mc, LocalPlayer player, Component message) {
		if (this.canGrind(player)) {
			player.closeContainer();
			this.enter(Phase.OPEN_GRINDSTONE);
		} else {
			this.finish(mc, new Ending(message, false));
		}
	}

	private void grind(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu) {
		ItemStack top = menu.getSlot(0).getItem();
		ItemStack bottom = menu.getSlot(1).getItem();
		// Exactly what the mod put in, and nothing else: anything more would be ground along with it, or block the grindstone.
		boolean asPlanned = this.grinding != null && bottom.isEmpty() && ItemStack.isSameItemSameComponents(top, this.grinding);
		if (asPlanned && menu.getSlot(2).hasItem()) {
			ItemStack result = menu.getSlot(2).getItem().copy();
			this.shiftClick(mc, player, menu, 2);
			if (menu.getSlot(2).hasItem()) {
				this.giveUpGrinding(mc, player, Component.translatable("autoenchanter.stop.full"));
				return;
			}
			this.grinding = null;
			this.grindRetries = 0;
			if (this.resettingGear) {
				this.gear = result;
				this.resettingGear = false;
				this.gearNeedsReset = false;
			} else {
				this.recycled++;
			}
			return;
		}
		if (!top.isEmpty() || !bottom.isEmpty()) {
			if (asPlanned && ++this.waited <= GRIND_WAIT) {
				return;
			}
			this.clearGrindstone(mc, player, menu);
			return;
		}
		if (this.grinding != null) {
			if (++this.grindRetries > GRIND_RETRIES) {
				this.giveUpGrinding(mc, player, Component.translatable("autoenchanter.stop.grindstone"));
				return;
			}
			this.retryGrinding(); // The server took it back out.
		}

		if (this.gearNeedsReset) {
			int slot = findSlot(menu, 3, stack -> ItemStack.isSameItemSameComponents(stack, this.gear));
			if (slot < 0) {
				this.gearNeedsReset = false;
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.gear_missing"), false));
				return;
			}
			this.waited = 0;
			this.resettingGear = true;
			this.grinding = this.gear;
			this.shiftClick(mc, player, menu, slot);
			return;
		}
		// Only touch books this run made: match each one exactly.
		while (Config.get().autoDisenchant && !this.misses.isEmpty()) {
			ItemStack miss = this.misses.removeLast();
			int slot = findSlot(menu, 3, stack -> ItemStack.isSameItemSameComponents(stack, miss));
			if (slot >= 0) {
				this.waited = 0;
				this.grinding = miss;
				this.shiftClick(mc, player, menu, slot);
				return;
			}
		}
		player.closeContainer();
		this.lastXp = player.totalExperience;
		this.xpStableTicks = 0;
		this.enter(Phase.COLLECT_XP);
	}

	/** Takes everything back out, so that the grindstone works again whatever ended up in it. */
	private void clearGrindstone(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu) {
		if (++this.grindRetries > GRIND_RETRIES) {
			this.giveUpGrinding(mc, player, Component.translatable("autoenchanter.stop.grindstone"));
			return;
		}
		for (int slot = 0; slot < 2; slot++) {
			if (menu.getSlot(slot).hasItem()) {
				this.shiftClick(mc, player, menu, slot);
			}
		}
		this.retryGrinding();
		this.cooldown = GRIND_WAIT; // Let the server catch up.
	}

	private void retryGrinding() {
		if (this.grinding != null && !this.resettingGear) {
			this.misses.add(this.grinding);
		}
		this.grinding = null;
		this.resettingGear = false;
		this.waited = 0;
	}

	private void giveUpGrinding(Minecraft mc, LocalPlayer player, Component message) {
		this.retryGrinding(); // Remembered for the next run.
		this.grindstoneFailed = true;
		this.gearNeedsReset = false;
		player.closeContainer(); // Hands back what is still in there, and shows the chat.
		this.finish(mc, new Ending(message, false));
	}

	private void collectXp(Minecraft mc, LocalPlayer player) {
		if (player.totalExperience != this.lastXp) {
			this.lastXp = player.totalExperience;
			this.xpStableTicks = 0;
		}
		if (++this.xpStableTicks < 20 && !this.timedOut()) {
			return;
		}
		if (this.ending != null) {
			this.cleanUp(mc, player);
		} else {
			this.enter(Phase.OPEN_TABLE);
		}
	}

	// ---- Anvil ----

	private @Nullable Combo readyCombo() {
		return this.combos.stream().filter(combo -> combo.parts.size() == 2).findFirst().orElse(null);
	}

	private void combine(Minecraft mc, LocalPlayer player, AnvilMenu menu) {
		Combo combo = this.readyCombo();
		if (combo == null) {
			player.closeContainer();
			this.cleanUp(mc, player);
			return;
		}

		if (menu.getSlot(2).hasItem()) {
			ItemStack result = menu.getSlot(2).getItem().copy();
			int cost = menu.getCost();
			if (!player.hasInfiniteMaterials() && player.experienceLevel < cost) {
				this.giveUpCombining(mc, player, combo, Component.translatable("autoenchanter.combine.levels", cost, player.experienceLevel));
				return;
			}
			this.shiftClick(mc, player, menu, 2);
			if (menu.getSlot(2).hasItem()) {
				this.giveUpCombining(mc, player, combo, Component.translatable("autoenchanter.stop.full"));
				return;
			}
			say(player, Component.translatable("autoenchanter.combined", describe(result)), ChatFormatting.GREEN);
			this.waited = 0;
			// Another pair may have shared one of these two books, or both.
			List<ItemStack> used = List.copyOf(combo.parts);
			this.combos.remove(combo);
			for (Combo other : this.combos) {
				other.parts.replaceAll(part -> used.stream().anyMatch(book -> book == part) ? result : part);
			}
			this.combos.removeIf(other -> other.parts.contains(result)
				&& EnchantmentHelper.getEnchantmentsForCrafting(result).getLevel(other.entry.holder) >= other.level);
			return;
		}

		for (int slot = 0; slot < 2; slot++) {
			if (!menu.getSlot(slot).hasItem()) {
				ItemStack part = combo.parts.get(slot);
				int from = findSlot(menu, 3, stack -> ItemStack.isSameItemSameComponents(stack, part));
				if (from < 0) {
					this.giveUpCombining(mc, player, combo, Component.translatable("autoenchanter.combine.missing"));
				} else {
					this.shiftClick(mc, player, menu, from);
				}
				return;
			}
		}
		if (this.timedOut()) {
			this.giveUpCombining(mc, player, combo, Component.translatable("autoenchanter.combine.refused"));
		}
	}

	/** Leaves the two books in the inventory and carries on with the rest. */
	private void giveUpCombining(Minecraft mc, LocalPlayer player, Combo combo, Component reason) {
		this.skipCombo(player, combo, reason);
		player.closeContainer();
		this.cleanUp(mc, player);
	}

	private void skipCombo(LocalPlayer player, Combo combo, Component reason) {
		this.combos.remove(combo);
		this.combineFailed = true;
		say(player, reason, ChatFormatting.YELLOW);
		say(player, Component.translatable("autoenchanter.combine.yourself", name(combo.entry, combo.level - 1), name(combo.entry, combo.level)),
			ChatFormatting.YELLOW);
	}

	// ---- Shared ----

	private void open(Minecraft mc, LocalPlayer player) {
		BlockPos pos;
		Class<? extends Screen> screen;
		Phase next;
		switch (this.phase) {
			case OPEN_TABLE -> {
				pos = this.table;
				screen = EnchantmentScreen.class;
				next = Phase.LOAD;
			}
			case OPEN_GRINDSTONE -> {
				pos = this.grindstone;
				screen = GrindstoneScreen.class;
				next = Phase.GRIND;
			}
			default -> {
				pos = this.anvil;
				screen = AnvilScreen.class;
				next = Phase.COMBINE;
			}
		}
		if (screen.isInstance(mc.screen)) {
			this.enter(next);
			return;
		}
		if (mc.screen != null || this.walkedAway(mc, player)) {
			return;
		}
		if (!this.aimed) {
			player.lookAt(EntityAnchorArgument.Anchor.EYES, pos.getCenter());
			this.aimed = true;
			this.pause();
			return;
		}
		if (this.waited % 40 == 0) {
			mc.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, TorchPlanner.hit(pos, Direction.UP));
			player.swing(InteractionHand.MAIN_HAND);
		}
		if (this.timedOut()) {
			this.abort(mc, Component.translatable("autoenchanter.stop.open"));
		}
	}

	private boolean walkedAway(Minecraft mc, LocalPlayer player) {
		if (inReach(player, this.table)) {
			return false;
		}
		this.abort(mc, Component.translatable("autoenchanter.stop.walked"));
		return true;
	}

	/** Ends the run in order: recycle what is left, combine books, take down torches, report. */
	private void finish(Minecraft mc, Ending ending) {
		this.ending = ending;
		this.editAttempts = 0;
		this.cleanUp(mc, mc.player);
	}

	private void cleanUp(Minecraft mc, LocalPlayer player) {
		if (this.canGrind(player)) {
			player.closeContainer();
			this.enter(Phase.OPEN_GRINDSTONE);
			return;
		}
		while (this.readyCombo() != null) {
			this.anvil = this.findBlock(player, state -> state.is(BlockTags.ANVIL));
			if (this.anvil != null) {
				player.closeContainer();
				this.enter(Phase.OPEN_ANVIL);
				return;
			}
			this.skipCombo(player, this.readyCombo(), Component.translatable("autoenchanter.combine.no_anvil"));
		}
		if (this.combineFailed && this.ending.success) {
			this.ending = new Ending(Component.translatable("autoenchanter.stop.uncombined"), false);
		}
		if (Config.get().removeTorchesWhenDone && this.editAttempts == 0) {
			List<TorchPlanner.Edit> removals = this.ownTorches.stream()
				.filter(pos -> inReach(player, pos) && TorchPlanner.isTorch(this.level.getBlockState(pos)))
				.map(pos -> new TorchPlanner.Edit(pos, false))
				.toList();
			if (!removals.isEmpty()) {
				this.beginEdits(mc, removals);
				return;
			}
		}
		this.report(mc, player, this.ending);
	}

	/** Stops at once, without touching the world again. */
	private void abort(Minecraft mc, Component message) {
		this.report(mc, mc.player, this.ending != null && this.ending.success ? this.ending : new Ending(message, false));
	}

	private void report(Minecraft mc, LocalPlayer player, Ending ending) {
		this.phase = Phase.IDLE;
		this.ending = null;
		this.restoreHand(mc, player);
		player.setYRot(this.yawBefore);
		player.setXRot(this.pitchBefore);
		this.lastMessage = ending.message.copy().withStyle(ending.success ? ChatFormatting.GREEN : ChatFormatting.RED);
		say(player, this.lastMessage, ending.success ? ChatFormatting.GREEN : ChatFormatting.RED);
		if (!ending.success && !this.remaining.isEmpty()) {
			MutableComponent missing = Component.empty();
			this.remaining.forEach((id, wanted) -> {
				if (!missing.getSiblings().isEmpty()) {
					missing.append(", ");
				}
				missing.append(name(this.odds.entry(id), wanted));
			});
			say(player, Component.translatable("autoenchanter.missing", missing), ChatFormatting.GRAY);
		}
		say(player, Component.translatable("autoenchanter.summary", this.rolled, this.kept, this.recycled), ChatFormatting.GRAY);
	}

	private void shiftClick(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu, int slot) {
		ItemStack before = menu.getSlot(slot).getItem().copy();
		Compat.shiftClick(mc, menu, slot);
		if (!before.isEmpty() && menu.getCarried().isEmpty() && ItemStack.matches(before, menu.getSlot(slot).getItem())) {
			this.moveByHand(mc, player, menu, slot);
		}
		this.pause();
	}

	/**
	 * Does what a shift-click does with ordinary clicks. Other mods can block shift-clicks: Inventory Profiles Next blocks all of
	 * them for as long as the last slot the player clicked is a locked one.
	 */
	private void moveByHand(Minecraft mc, LocalPlayer player, AbstractContainerMenu menu, int from) {
		ItemStack moving = menu.getSlot(from).getItem().copy();
		boolean out = menu.getSlot(from).container != player.getInventory();
		List<Integer> targets = new ArrayList<>();
		for (boolean merge : new boolean[]{true, false}) {
			for (int slot = 0; slot < menu.slots.size(); slot++) {
				Slot target = menu.getSlot(slot);
				ItemStack there = target.getItem();
				boolean inInventory = target.container == player.getInventory();
				boolean fits = merge ? ItemStack.isSameItemSameComponents(there, moving) && there.getCount() < target.getMaxStackSize(there)
					: there.isEmpty() && !(inInventory && LockedSlots.contains(target.getContainerSlot()));
				// The table's first slot takes anything, but lapis belongs in the second.
				boolean wrongSlot = menu instanceof EnchantmentMenu && slot == 0 && moving.is(Items.LAPIS_LAZULI);
				if (inInventory == out && fits && !wrongSlot && target.mayPlace(moving)) {
					targets.add(slot);
				}
			}
		}
		if (targets.isEmpty()) {
			return;
		}
		Compat.click(mc, menu, from);
		for (int target : targets) {
			if (menu.getCarried().isEmpty()) {
				return;
			}
			Compat.click(mc, menu, target);
		}
		if (!menu.getCarried().isEmpty()) {
			Compat.click(mc, menu, from);
		}
	}

	/** Like findSlot, for supplies: leaves the slots alone that the player locked. */
	private static int findSupply(LocalPlayer player, AbstractContainerMenu menu, Predicate<ItemStack> filter) {
		for (int slot = 2; slot < menu.slots.size(); slot++) {
			ItemStack stack = menu.getSlot(slot).getItem();
			if (!stack.isEmpty() && filter.test(stack) && !isLocked(player, menu.getSlot(slot))) {
				return slot;
			}
		}
		return -1;
	}

	private static boolean isLocked(LocalPlayer player, Slot slot) {
		return slot.container == player.getInventory() && LockedSlots.contains(slot.getContainerSlot());
	}

	private static int findSlot(AbstractContainerMenu menu, int from, Predicate<ItemStack> filter) {
		for (int slot = from; slot < menu.slots.size(); slot++) {
			ItemStack stack = menu.getSlot(slot).getItem();
			if (!stack.isEmpty() && filter.test(stack)) {
				return slot;
			}
		}
		return -1;
	}

	private static boolean isPlainBook(ItemStack stack) {
		return stack.is(Items.BOOK) && stack.isEnchantable();
	}

	private static boolean inReach(LocalPlayer player, BlockPos pos) {
		return player.isWithinBlockInteractionRange(pos, 0);
	}

	private static String id(Holder<Enchantment> enchantment) {
		return enchantment.unwrapKey().map(key -> key.identifier().toString()).orElse("");
	}

	private static boolean atLeast(Map<String, Integer> levels, Holder<Enchantment> enchantment, int level) {
		Integer wanted = levels.get(id(enchantment));
		return wanted != null && level >= wanted;
	}

	public static MutableComponent name(EnchantOdds.Entry entry, int level) {
		MutableComponent name = entry.holder.value().description().copy();
		return entry.maxLevel == 1 ? name : name.append(CommonComponents.SPACE).append(Component.translatable("enchantment.level." + level));
	}

	private static Component describe(ItemStack book) {
		MutableComponent text = Component.empty();
		for (Object2IntMap.Entry<Holder<Enchantment>> entry : EnchantmentHelper.getEnchantmentsForCrafting(book).entrySet()) {
			if (!text.getSiblings().isEmpty()) {
				text.append(", ");
			}
			text.append(Enchantment.getFullname(entry.getKey(), entry.getIntValue()));
		}
		return text;
	}

	private static void say(LocalPlayer player, Component message, ChatFormatting color) {
		Compat.say(player, Component.literal("[Auto Enchanter] ").withStyle(ChatFormatting.LIGHT_PURPLE)
			.append(message.copy().withStyle(color)));
	}
}
