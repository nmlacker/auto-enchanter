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
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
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
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/** Runs the enchanting loop, one small action at a time, from the client tick. */
public final class Engine {
	public static final Engine INSTANCE = new Engine();

	private static final int TIMEOUT = 100;
	private static final int MAX_EDIT_ATTEMPTS = 3;
	/** Move torches only when that makes rolls this much better. */
	private static final double WORTH_MOVING = 1.25;
	/** Settle for this share of the best score if it takes fewer torches. */
	private static final double NEARLY_BEST = 0.9;
	/** Below this share of the odds a high-level player would have, stop instead of wasting levels. */
	private static final double POOR_ODDS = 0.05;

	private enum Phase { IDLE, OPEN_TABLE, LOAD, DECIDE, RESULT, TORCHES, OPEN_GRINDSTONE, GRIND, COLLECT_XP }

	/** How a run is going to end, once the leftovers are cleaned up. */
	private record Ending(Component message, boolean success) {
	}

	private Phase phase = Phase.IDLE;
	private int cooldown;
	private int waited;

	private ClientLevel level;
	private BlockPos table;
	private BlockPos grindstone;
	private EnchantOdds odds;
	private final Map<String, Integer> remaining = new HashMap<>();
	private EnchantOdds.GoalOdds goalOdds;
	private final List<ItemStack> misses = new ArrayList<>();
	private int rolled;
	private int kept;
	private int recycled;
	private boolean torchHintShown;
	private @Nullable Ending ending;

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

	public Set<BlockPos> ownTorches() {
		return this.ownTorches;
	}

	/** Called when the player right-clicks an enchanting table. */
	public void tableUsed(BlockPos pos) {
		if (!this.isRunning()) {
			this.table = pos.immutable();
		}
	}

	public @Nullable BlockPos table() {
		return this.table;
	}

	public void start(Minecraft mc, EnchantOdds odds) {
		LocalPlayer player = mc.player;
		if (this.isRunning() || player == null || mc.level == null) {
			return;
		}
		if (this.table == null || !mc.level.getBlockState(this.table).is(Blocks.ENCHANTING_TABLE) || !inReach(player, this.table)) {
			say(player, Component.translatable("autoenchanter.stop.no_table"), ChatFormatting.RED);
			return;
		}
		this.remaining.clear();
		boolean tableCannotMakeSome = false;
		for (Map.Entry<String, Integer> goal : Config.get().goals.entrySet()) {
			EnchantOdds.Entry entry = odds.entry(goal.getKey());
			if (entry == null) {
				continue;
			}
			int wanted = Math.min(goal.getValue(), entry.maxLevel);
			if (entry.bestTableLevel >= wanted) {
				this.remaining.put(entry.id, wanted);
			} else {
				tableCannotMakeSome = true;
				say(player, BookSources.title(entry, wanted), ChatFormatting.GOLD);
				BookSources.of(entry, wanted).forEach(source -> Compat.say(player, source));
			}
		}
		if (this.remaining.isEmpty() && tableCannotMakeSome) {
			// Nothing to roll: close the table so the chat can be read.
			player.closeContainer();
			return;
		}
		if (this.remaining.isEmpty()) {
			say(player, Component.translatable("autoenchanter.stop.no_goal"), ChatFormatting.RED);
			return;
		}

		if (this.level != mc.level) {
			this.ownTorches.clear();
		}
		this.level = mc.level;
		this.odds = odds;
		this.goalOdds = odds.forGoals(this.remaining);
		this.grindstone = this.findGrindstone(player);
		this.misses.clear();
		this.rolled = 0;
		this.kept = 0;
		this.recycled = 0;
		this.torchHintShown = false;
		this.ending = null;
		this.edits.clear();
		this.editAttempts = 0;
		this.swappedSlot = -1;
		this.selectedBefore = player.getInventory().getSelectedSlot();
		this.yawBefore = player.getYRot();
		this.pitchBefore = player.getXRot();
		this.enter(Phase.LOAD);
	}

	/** Stop button: tidy up the torches, then stop. */
	public void requestStop(Minecraft mc) {
		if (this.isRunning() && this.ending == null) {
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
			case OPEN_TABLE, OPEN_GRINDSTONE -> this.open(mc, player);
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
		ItemStack input = menu.getSlot(0).getItem();
		if (!input.isEmpty() && !isPlainBook(input)) {
			this.shiftClick(mc, player, menu, 0);
			if (menu.getSlot(0).hasItem()) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.full"));
			}
			return;
		}

		if (!player.hasInfiniteMaterials() && menu.getGoldCount() < EnchantOdds.BUTTONS) {
			int lapis = findSlot(menu, 2, stack -> stack.is(Items.LAPIS_LAZULI));
			if (lapis >= 0) {
				this.shiftClick(mc, player, menu, lapis);
				return;
			}
			if (menu.getGoldCount() == 0) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.lapis"), false));
				return;
			}
		}

		if (input.isEmpty()) {
			int book = findSlot(menu, 2, Engine::isPlainBook);
			if (book < 0) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.books"));
				return;
			}
			// The finished book needs a slot of its own.
			if (player.getInventory().getFreeSlot() < 0 && menu.getSlot(book).getItem().getCount() > 1) {
				this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.full"));
				return;
			}
			this.shiftClick(mc, player, menu, book);
		}
		this.enter(Phase.DECIDE);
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
		int torches = countTorches(player);
		TorchPlanner planner = new TorchPlanner(player, this.level, this.table, this.ownTorches, torches, config);
		EnchantOdds.Outlook here = this.goalOdds.outlook(planner.currentShelves, xpLevel, config.cheapRerolls);
		EnchantOdds.Outlook best = here;
		EnchantOdds.Outlook ideal = EnchantOdds.Outlook.NONE;
		int bestShelves = planner.currentShelves;
		for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
			if (!planner.canReach(shelves)) {
				continue;
			}
			EnchantOdds.Outlook outlook = this.goalOdds.outlook(shelves, xpLevel, config.cheapRerolls);
			if (outlook.score() > best.score()) {
				best = outlook;
				bestShelves = shelves;
			}
			EnchantOdds.Outlook unlimited = this.goalOdds.outlook(shelves, Integer.MAX_VALUE, config.cheapRerolls);
			if (unlimited.score() > ideal.score()) {
				ideal = unlimited;
			}
		}

		if (ideal.score() <= 0) {
			this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.shelves", planner.currentShelves, this.shelvesNeeded()), false));
			return;
		}
		if (best.score() < ideal.score() * POOR_ODDS) {
			this.finishOrGrind(mc, player, Component.translatable("autoenchanter.stop.levels", this.levelNeeded(planner, ideal.score()), xpLevel));
			return;
		}

		if (config.useTorches && !this.torchHintShown) {
			this.hintMissingTorches(player, xpLevel, torches, best.score());
		}
		if (bestShelves != planner.currentShelves && best.score() > here.score() * WORTH_MOVING) {
			int target = bestShelves;
			for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
				if (planner.canReach(shelves) && planner.changesFor(shelves) < planner.changesFor(target)
					&& this.goalOdds.outlook(shelves, xpLevel, config.cheapRerolls).score() >= best.score() * NEARLY_BEST) {
					target = shelves;
				}
			}
			this.beginEdits(mc, planner.editsFor(target));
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

	private void hintMissingTorches(LocalPlayer player, int xpLevel, int torches, double score) {
		Config config = Config.get();
		TorchPlanner unlimited = new TorchPlanner(player, this.level, this.table, this.ownTorches, Integer.MAX_VALUE, config);
		int wanted = -1;
		double wantedScore = score * WORTH_MOVING;
		for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
			double candidate = unlimited.canReach(shelves) ? this.goalOdds.outlook(shelves, xpLevel, config.cheapRerolls).score() : 0;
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
			if (this.goalOdds.outlook(shelves, Integer.MAX_VALUE, true).score() > 0) {
				return shelves;
			}
		}
		return EnchantOdds.MAX_SHELVES;
	}

	private int levelNeeded(TorchPlanner planner, double idealScore) {
		for (int xpLevel = 1; xpLevel < 100; xpLevel++) {
			for (int shelves = 0; shelves <= EnchantOdds.MAX_SHELVES; shelves++) {
				if (planner.canReach(shelves)
					&& this.goalOdds.outlook(shelves, xpLevel, Config.get().cheapRerolls).score() >= idealScore * POOR_ODDS) {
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
		if (!result.is(Items.ENCHANTED_BOOK)) {
			if (this.timedOut()) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.timeout"), false));
			}
			return;
		}

		this.shiftClick(mc, player, menu, 0);
		this.rolled++;

		boolean foundGoal = false;
		boolean worthKeeping = false;
		for (Object2IntMap.Entry<Holder<Enchantment>> entry : EnchantmentHelper.getEnchantmentsForCrafting(result).entrySet()) {
			if (atLeast(this.remaining, entry.getKey(), entry.getIntValue())) {
				foundGoal = true;
				this.remaining.remove(id(entry.getKey()));
			}
			worthKeeping |= this.isWorthKeeping(entry.getKey(), entry.getIntValue());
		}

		if (foundGoal) {
			this.kept++;
			say(player, Component.translatable("autoenchanter.found", describe(result)), ChatFormatting.GREEN);
			if (this.remaining.isEmpty()) {
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.done"), true));
				return;
			}
			this.goalOdds = this.odds.forGoals(this.remaining);
		} else if (worthKeeping) {
			this.kept++;
			say(player, Component.translatable("autoenchanter.kept", describe(result)), ChatFormatting.AQUA);
		} else {
			this.misses.add(result);
		}
		this.enter(Phase.LOAD);
	}

	private boolean isWorthKeeping(Holder<Enchantment> enchantment, int level) {
		Config config = Config.get();
		if (atLeast(config.alwaysKeep, enchantment, level)) {
			return true;
		}
		if (!config.keepMaxBooks) {
			return false;
		}
		int max = enchantment.value().getMaxLevel();
		EnchantOdds.Entry entry = this.odds.entry(id(enchantment));
		if (config.bestTableLevelCountsAsMax && entry != null) {
			max = Math.min(max, entry.bestTableLevel);
		}
		return level >= max;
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

	private @Nullable BlockPos findGrindstone(LocalPlayer player) {
		BlockPos nearest = null;
		double nearestDistance = Double.MAX_VALUE;
		int range = (int) Math.ceil(player.blockInteractionRange()) + 1;
		BlockPos eyes = BlockPos.containing(player.getEyePosition());
		for (BlockPos pos : BlockPos.betweenClosed(eyes.offset(-range, -range, -range), eyes.offset(range, range, range))) {
			double distance = pos.distToCenterSqr(player.getEyePosition());
			if (distance < nearestDistance && inReach(player, pos) && this.level.getBlockState(pos).is(Blocks.GRINDSTONE)) {
				nearest = pos.immutable();
				nearestDistance = distance;
			}
		}
		return nearest;
	}

	private boolean canGrind(LocalPlayer player) {
		return Config.get().autoDisenchant && !this.misses.isEmpty() && this.grindstone != null && inReach(player, this.grindstone)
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
		if (menu.getSlot(2).hasItem()) {
			this.shiftClick(mc, player, menu, 2);
			if (menu.getSlot(2).hasItem()) {
				this.misses.clear();
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.full"), false));
			} else {
				this.recycled++;
			}
			return;
		}
		if (menu.getSlot(0).hasItem() || menu.getSlot(1).hasItem()) {
			if (this.timedOut()) {
				this.misses.clear();
				this.finish(mc, new Ending(Component.translatable("autoenchanter.stop.timeout"), false));
			}
			return;
		}

		// Only touch books this run made: match each one exactly.
		while (!this.misses.isEmpty()) {
			ItemStack miss = this.misses.removeLast();
			int slot = findSlot(menu, 3, stack -> ItemStack.isSameItemSameComponents(stack, miss));
			if (slot >= 0) {
				this.waited = 0;
				this.shiftClick(mc, player, menu, slot);
				return;
			}
		}
		player.closeContainer();
		this.lastXp = player.totalExperience;
		this.xpStableTicks = 0;
		this.enter(Phase.COLLECT_XP);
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

	// ---- Shared ----

	private void open(Minecraft mc, LocalPlayer player) {
		boolean isTable = this.phase == Phase.OPEN_TABLE;
		if (isTable ? mc.screen instanceof EnchantmentScreen : mc.screen instanceof GrindstoneScreen) {
			this.enter(isTable ? Phase.LOAD : Phase.GRIND);
			return;
		}
		if (mc.screen != null || this.walkedAway(mc, player)) {
			return;
		}
		BlockPos pos = isTable ? this.table : this.grindstone;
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

	/** Ends the run in order: recycle what is left, take down torches, report. */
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
		say(player, ending.message, ending.success ? ChatFormatting.GREEN : ChatFormatting.RED);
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
		Compat.shiftClick(mc, menu, slot);
		this.pause();
	}

	private static int findSlot(AbstractContainerMenu menu, int from, java.util.function.Predicate<ItemStack> filter) {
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
