package dev.autoenchanter;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.EnchantmentInstance;

/** Runs the mod in a real client against a real (integrated) server. */
public class AutoEnchanterGameTest implements FabricClientGameTest {
	private static final BlockPos TABLE = new BlockPos(0, 101, 0);

	@Override
	public void runTest(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			run(world, "gamerule spawn_mobs false", "gamemode survival @p", "tp @p 0.5 101 1.5",
				"fill -4 100 -4 4 100 4 stone", "fill -2 101 -2 2 102 2 bookshelf", "fill -1 101 -1 1 102 1 air",
				"fill 0 101 2 0 102 2 air", "setblock 0 101 0 enchanting_table", "setblock 1 103 0 grindstone[face=floor]",
				"tp @p 0.5 101 1.5");
			TestCompat.waitForChunks(world);
			context.runOnClient(mc -> mc.options.pauseOnLostFocus = false);

			this.oddsMatchVanilla(context, world);
			this.listAndStopControls(context, world);
			this.sourcesOfOtherBooks(context, world);
			this.lowLevelGoalUsesTorches(context, world);
			this.missesAreRecycled(context, world);
			this.stopsSafely(context, world);
		}
	}

	private void oddsMatchVanilla(ClientGameTestContext context, TestSingleplayerContext world) {
		EnchantOdds odds = context.computeOnClient(mc -> EnchantOdds.forWorld(mc.level.registryAccess())).join();
		check(odds.entry("minecraft:efficiency").bestTableLevel == 4, "Efficiency should cap at IV on books");
		check(odds.entry("minecraft:protection").bestTableLevel == 4, "Protection IV should be possible");
		check(odds.entry("minecraft:fortune").bestTableLevel == 3, "Fortune III should be possible");
		world.getServer().runOnServer(server -> {
			var tag = server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(EnchantmentTags.IN_ENCHANTING_TABLE).orElseThrow();
			RandomSource random = RandomSource.create(42);
			int samples = 40_000;
			Map<String, Integer> goals = Map.of("minecraft:efficiency", 4, "minecraft:unbreaking", 3, "minecraft:protection", 1,
				"minecraft:fortune", 3, "minecraft:silk_touch", 1);
			for (int cost : new int[]{3, 12, 21, 30}) {
				Map<String, Integer> hits = new TreeMap<>();
				for (int i = 0; i < samples; i++) {
					List<EnchantmentInstance> list = EnchantmentHelper.selectEnchantment(random, new ItemStack(Items.BOOK), cost, tag.stream());
					if (list.size() > 1) {
						list.remove(random.nextInt(list.size()));
					}
					for (EnchantmentInstance e : list) {
						String id = e.enchantment().unwrapKey().orElseThrow().identifier().toString();
						if (goals.getOrDefault(id, 99) <= e.level()) {
							hits.merge(id, 1, Integer::sum);
						}
					}
				}
				goals.forEach((id, level) -> {
					double real = hits.getOrDefault(id, 0) / (double) samples;
					double ours = odds.chanceAtCost(id, level, cost);
					System.out.printf("[odds] cost %d %s %d: vanilla %.4f, mod %.4f%n", cost, id, level, real, ours);
					check(Math.abs(real - ours) < 0.01, "odds differ for " + id + " at " + cost);
				});
			}
		});
	}

	private void listAndStopControls(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of(), 100, "book 64", "lapis_lazuli 64");
		this.openTable(context);
		context.waitTicks(3);
		// First row of the list, in window pixels at the test's fixed GUI scale of 2.
		context.getInput().setCursorPos(100, 60);
		context.getInput().pressMouse(0);
		context.waitTicks(2);
		check(Config.get().goals.equals(Map.of("minecraft:aqua_affinity", 1)), "click did not select: " + Config.get().goals);
		context.getInput().pressMouse(1);
		context.waitTicks(2);
		check(Config.get().goals.isEmpty(), "right-click did not clear");
		context.getInput().setCursorPos(100, 228);
		context.getInput().pressMouse(0);
		context.waitTicks(2);
		check(Config.get().goals.equals(Map.of("minecraft:efficiency", 5)), "Efficiency V not selected: " + Config.get().goals);
		context.takeScreenshot("tooltip");
		context.getInput().pressMouse(0);
		context.waitTicks(2);
		check(Config.get().goals.equals(Map.of("minecraft:efficiency", 4)), "second click should give Efficiency IV");
		context.getInput().pressMouse(1);
		context.waitTicks(2);
		context.getInput().scroll(-3);
		context.getInput().pressMouse(0);
		context.waitTicks(2);
		check(Config.get().goals.size() == 1 && !Config.get().goals.containsKey("minecraft:efficiency"), "list did not scroll: " + Config.get().goals);

		context.runOnClient(mc -> {
			Config.get().goals.clear();
			Config.get().goals.put("minecraft:fortune", 3);
		});
		context.waitTicks(2);
		context.clickScreenButton("autoenchanter.panel.start");
		context.waitTicks(40);
		context.clickScreenButton("autoenchanter.panel.stop");
		this.waitUntilStopped(context, 1000);
		this.report(context, "stop button");
		check(this.lastMessages(context).contains("Stopped. |") || this.lastMessages(context).contains("Done"), "stop button did not stop");

		this.prepare(context, world, Map.of("minecraft:fortune", 3), 100, "book 64", "lapis_lazuli 64");
		this.openTable(context);
		context.clickScreenButton("autoenchanter.panel.start");
		context.waitTicks(3); // Before the first roll, so that a lucky book cannot end the run first.
		context.getInput().pressKey(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE);
		this.waitUntilStopped(context, 100);
		this.report(context, "escape");
		check(this.lastMessages(context).contains("closed the screen"), "escape did not stop");
		check(this.booksInGame(context) == 64, "books lost on escape");
	}

	private void sourcesOfOtherBooks(ClientGameTestContext context, TestSingleplayerContext world) {
		this.expectSources(context, world, "minecraft:mending", 1, "Librarian", "vaults", "Fishing", "dungeons");
		this.expectSources(context, world, "minecraft:efficiency", 5, "two Efficiency IV", "Librarian", "vaults", "dungeons");
		check(!this.lastMessages(context).contains("Fishing"), "level 30 loot cannot give Efficiency V");
		this.expectSources(context, world, "minecraft:swift_sneak", 3, "two Swift Sneak II", "Ancient cities");
		check(!this.lastMessages(context).contains("Librarian"), "librarians do not sell Swift Sneak");
		this.expectSources(context, world, "minecraft:soul_speed", 1, "piglin");
		this.expectSources(context, world, "minecraft:wind_burst", 1, "ominous vaults");
		context.takeScreenshot("sources-chat");
	}

	private void expectSources(ClientGameTestContext context, TestSingleplayerContext world, String id, int level, String... expected) {
		this.prepare(context, world, Map.of(id, level), 30, "book 5", "lapis_lazuli 5");
		this.openTable(context);
		context.waitTicks(2);
		context.clickScreenButton("autoenchanter.panel.start");
		context.waitTicks(3);
		this.report(context, "sources");
		check(context.computeOnClient(mc -> !Engine.INSTANCE.isRunning() && mc.screen == null), "should not roll for " + id);
		for (String text : expected) {
			check(this.lastMessages(context).contains(text), id + " should mention " + text);
		}
	}

	/** Protection I is likeliest with few shelves, so the mod has to block some and clean up afterwards. */
	private void lowLevelGoalUsesTorches(ClientGameTestContext context, TestSingleplayerContext world) {
		// When the first offer already shows the goal, the mod takes it and needs no torches: try again.
		for (int attempt = 0; attempt < 6; attempt++) {
			if (this.rollWithTorches(context, world)) {
				return;
			}
		}
		check(false, "no torches were placed");
	}

	private boolean rollWithTorches(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of("minecraft:protection", 1), 60, "stick", "book 64", "lapis_lazuli 64");
		// Torches outside the hotbar have to be fetched, and the hand put back.
		run(world, "item replace entity @p container.20 with torch 32");
		this.openTable(context);
		context.waitTicks(5);
		context.takeScreenshot("panel");
		context.clickScreenButton("autoenchanter.panel.settings");
		context.waitTicks(5);
		context.takeScreenshot("settings");
		context.clickScreenButton("gui.done");
		context.waitForScreen(EnchantmentScreen.class);
		context.clickScreenButton("autoenchanter.panel.start");

		Set<BlockPos> placed = new HashSet<>();
		boolean shot = false;
		for (int tick = 0; tick < 4000 && context.computeOnClient(mc -> Engine.INSTANCE.isRunning()); tick++) {
			context.waitTick();
			placed.addAll(context.computeOnClient(mc -> Set.copyOf(Engine.INSTANCE.ownTorches())));
			if (!shot && !placed.isEmpty() && context.computeOnClient(mc -> mc.screen instanceof EnchantmentScreen)) {
				context.takeScreenshot("rolling");
				shot = true;
			}
		}
		this.report(context, "torches (" + placed.size() + " placed)");
		check(this.lastMessages(context).contains("Done"), "goal not reached");
		check(this.count(context, "protection") > 0, "no Protection book");
		world.getServer().runOnServer(server -> placed.forEach(pos ->
			check(server.overworld().getBlockState(pos).isAir(), "torch left at " + pos)));
		check(this.count(context, Items.STICK) == 1 && context.computeOnClient(mc -> mc.player.getInventory().getItem(0).is(Items.STICK)), "hand not restored");
		check(this.booksInGame(context) == 64, "books lost: " + this.booksInGame(context));
		return !placed.isEmpty();
	}

	/** Five books are not enough for a rare goal, so the run has to go through the grindstone repeatedly. */
	private void missesAreRecycled(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of("minecraft:silk_touch", 1, "minecraft:unbreaking", 3), 200, "book 5", "lapis_lazuli 20", "torch 32",
			"enchanted_book[stored_enchantments={\"minecraft:sharpness\":1,\"minecraft:mending\":1}]");
		this.openTable(context);
		context.clickScreenButton("autoenchanter.panel.start");
		this.waitUntilStopped(context, 12000);
		this.report(context, "recycling");
		String messages = this.lastMessages(context);
		check(messages.contains("Done") || messages.contains("out of"), "unexpected ending: " + messages);
		check(!messages.contains(" 0 disenchanted"), "nothing was disenchanted");
		check(this.count(context, "mending") == 1, "the player's own book was ground");
		check(this.booksInGame(context) == 6, "books lost: " + this.booksInGame(context));
	}

	private void stopsSafely(ClientGameTestContext context, TestSingleplayerContext world) {
		Map<String, Integer> rare = Map.of("minecraft:fortune", 3);
		this.expectStop(context, world, rare, 100, "out of lapis", "book 10");
		this.expectStop(context, world, rare, 100, "out of books", "lapis_lazuli 10");
		this.expectStop(context, world, rare, 5, "out of levels", "book 10", "lapis_lazuli 10");
		this.expectStop(context, world, rare, 100, "out of lapis", "book 10", "lapis_lazuli 2");
		this.expectStop(context, world, rare, 31, "out of levels", "book 64", "lapis_lazuli 64");

		run(world, "fill -2 101 -2 2 101 -2 air", "fill -2 102 -2 2 102 2 air");
		this.expectStop(context, world, rare, 100, "not enough bookshelves", "book 10", "lapis_lazuli 10");
	}

	private void expectStop(ClientGameTestContext context, TestSingleplayerContext world, Map<String, Integer> goals, int levels, String expected, String... items) {
		this.prepare(context, world, goals, levels, items);
		this.openTable(context);
		context.clickScreenButton("autoenchanter.panel.start");
		this.waitUntilStopped(context, 6000);
		this.report(context, expected);
		String messages = this.lastMessages(context);
		check(messages.contains(expected) || messages.contains("Done"), "expected '" + expected + "' but got: " + messages);
	}

	private void prepare(ClientGameTestContext context, TestSingleplayerContext world, Map<String, Integer> goals, int levels, String... items) {
		context.runOnClient(mc -> {
			if (mc.screen != null) {
				mc.player.closeContainer();
			}
			mc.gui.getChat().clearMessages(false);
			Config config = Config.get();
			config.goals.clear();
			config.goals.putAll(goals);
			config.actionDelay = 1;
		});
		context.waitTicks(3);
		run(world, "clear @p", "kill @e[type=item]", "kill @e[type=experience_orb]", "xp set @p 0 levels", "xp set @p 0 points", "xp set @p " + levels + " levels");
		for (String item : items) {
			run(world, "give @p " + item);
		}
		context.waitTicks(5);
	}

	private void openTable(ClientGameTestContext context) {
		context.runOnClient(mc -> mc.player.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, TABLE.getCenter()));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(EnchantmentScreen.class);
	}

	private void waitUntilStopped(ClientGameTestContext context, int ticks) {
		context.waitFor(mc -> !Engine.INSTANCE.isRunning(), ticks);
		context.waitTicks(5);
	}

	private void report(ClientGameTestContext context, String name) {
		System.out.println("[test] " + name + " -> " + this.lastMessages(context));
	}

	private String lastMessages(ClientGameTestContext context) {
		return context.computeOnClient(mc -> TestCompat.recentMessages());
	}

	private int count(ClientGameTestContext context, Item item) {
		return this.sum(context, stack -> stack.is(item));
	}

	private int count(ClientGameTestContext context, String enchantment) {
		return this.sum(context, stack -> EnchantmentHelper.getEnchantmentsForCrafting(stack).keySet().stream()
			.anyMatch(holder -> holder.unwrapKey().orElseThrow().identifier().getPath().equals(enchantment)));
	}

	/** Plain and enchanted books, including one still lying in the table. */
	private int booksInGame(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			if (mc.screen != null) {
				mc.player.closeContainer();
			}
		});
		context.waitTicks(5);
		return this.sum(context, stack -> stack.is(Items.BOOK) || stack.is(Items.ENCHANTED_BOOK));
	}

	private int sum(ClientGameTestContext context, java.util.function.Predicate<ItemStack> filter) {
		return context.computeOnClient((Minecraft mc) -> mc.player.getInventory().getNonEquipmentItems().stream().filter(filter).mapToInt(ItemStack::getCount).sum());
	}

	private static void run(TestSingleplayerContext world, String... commands) {
		for (String command : commands) {
			world.getServer().runCommand(command);
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
