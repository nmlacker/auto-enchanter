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

			// -Pshard=1 or -Pshard=2 runs one half, so that two clients can share the work.
			String shard = System.getProperty("autoenchanter.shard", "");
			if (shard.equals("3")) {
				this.worksWithDelay(context, world);
				return;
			}
			if (shard.equals("4")) {
				this.keepsOnlyMaxLevels(context);
				this.ownedBooksCount(context, world);
				this.leftoversAreGround(context, world);
				this.grindstoneRecovers(context, world);
				this.shiftClicksBlocked(context, world);
				return;
			}
			if (!shard.equals("2")) {
				this.oddsMatchVanilla(context, world);
				this.gearOddsMatchVanilla(context, world);
				this.presetsAreValid(context);
				this.listAndStopControls(context, world);
				this.sourcesOfOtherBooks(context, world);
				this.lowLevelGoalUsesTorches(context, world);
				this.missesAreRecycled(context, world);
				this.oddLapisStacks(context, world);
				this.fullInventory(context, world);
				this.stopsSafely(context, world);
			}
			if (!shard.equals("1")) {
				run(world, "fill -2 101 -2 2 102 2 bookshelf", "fill -1 101 -1 1 102 1 air", "fill 0 101 2 0 102 2 air",
					"setblock 0 101 0 enchanting_table", "tp @p 0.5 101 1.5");
				this.presetIsRolled(context, world);
				this.twoBooksAreCombined(context, world);
				this.gearIsRolled(context, world);
				this.gearIsResetAfterMisses(context, world);
				this.gearIsRefused(context, world);
			}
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

	private void gearOddsMatchVanilla(ClientGameTestContext context, TestSingleplayerContext world) {
		record Case(Item item, Map<String, Integer> goals) {
		}
		for (Case test : List.of(
			new Case(Items.GOLDEN_PICKAXE, Map.of("minecraft:efficiency", 5)),
			new Case(Items.GOLDEN_PICKAXE, Map.of("minecraft:efficiency", 3, "minecraft:unbreaking", 3)),
			new Case(Items.NETHERITE_PICKAXE, Map.of("minecraft:fortune", 3)),
			new Case(Items.DIAMOND_CHESTPLATE, Map.of("minecraft:protection", 4)),
			new Case(Items.DIAMOND_PICKAXE, Map.of("minecraft:efficiency", 5)))) {
			EnchantOdds.Gear gear = context.computeOnClient(mc -> EnchantOdds.forGear(mc.level.registryAccess(), new ItemStack(test.item), test.goals)).join();
			world.getServer().runOnServer(server -> {
				var tag = server.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).get(EnchantmentTags.IN_ENCHANTING_TABLE).orElseThrow();
				RandomSource random = RandomSource.create(7);
				int samples = 40_000;
				int hits = 0;
				for (int i = 0; i < samples; i++) {
					long matches = EnchantmentHelper.selectEnchantment(random, new ItemStack(test.item), 30, tag.stream()).stream()
						.filter(e -> test.goals.getOrDefault(e.enchantment().unwrapKey().orElseThrow().identifier().toString(), 99) <= e.level()).count();
					hits += matches == test.goals.size() ? 1 : 0;
				}
				double real = hits / (double) samples;
				double ours = EnchantOdds.chanceAtCost(gear.goals(), 30);
				System.out.printf("[odds] cost 30 %s %s: vanilla %.4f, mod %.4f%n", test.item, test.goals, real, ours);
				check(Math.abs(real - ours) < 0.01, "gear odds differ for " + test.item + " " + test.goals);
			});
			if (test.item == Items.DIAMOND_PICKAXE) {
				check(!gear.goals().possible() && gear.table().entry("minecraft:efficiency").bestTableLevel == 4, "Efficiency V should be impossible on diamond");
			}
		}
	}

	private void twoBooksAreCombined(ClientGameTestContext context, TestSingleplayerContext world) {
		// Anvils fall, so it needs a block below.
		run(world, "setblock -1 103 0 stone", "setblock -1 104 0 anvil", "setblock 1 103 0 grindstone[face=floor]");
		this.prepare(context, world, Map.of("minecraft:efficiency", 5), 300, "book 64", "book 64", "lapis_lazuli 64", "lapis_lazuli 64", "lapis_lazuli 64");
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "two books");
		check(this.lastMessages(context).contains("Combined: ") && this.lastMessages(context).contains("Done"), "books were not combined");
		check(this.countLevel(context, "efficiency", 5) == 1, "no Efficiency V book");

		// Without an anvil the two books stay in the inventory.
		run(world, "setblock -1 104 0 air");
		this.prepare(context, world, Map.of("minecraft:efficiency", 5), 300, "book 64", "book 64", "lapis_lazuli 64", "lapis_lazuli 64", "lapis_lazuli 64");
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "two books, no anvil");
		check(this.lastMessages(context).contains("no anvil") && this.lastMessages(context).contains("still need combining"), "missing anvil not reported");
		check(this.countLevel(context, "efficiency", 4) >= 2, "the two books are gone");
	}

	/** With spare books, those are used to change the offers, and the tool is only enchanted when it shows the goal. */
	private void gearIsRolled(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of("minecraft:efficiency", 5), 300, "golden_pickaxe[damage=5,custom_name=\"Digger\"]", "book 64", "book 64",
			"lapis_lazuli 64", "lapis_lazuli 64", "lapis_lazuli 64");
		this.startWithGear(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "gear");
		check(this.lastMessages(context).contains("Done, your Digger"), "gear run did not succeed");
		this.checkPickaxe(context, "efficiency", 5);
	}

	/** Without books the tool itself is enchanted and cleared in the grindstone until both goals land together. */
	private void gearIsResetAfterMisses(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of("minecraft:efficiency", 4, "minecraft:fortune", 2), 300, "golden_pickaxe[damage=5,custom_name=\"Digger\"]", "lapis_lazuli 64", "lapis_lazuli 64");
		this.startWithGear(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "gear, two goals");
		if (this.lastMessages(context).contains("Done, your Digger")) {
			this.checkPickaxe(context, "efficiency", 4);
			this.checkPickaxe(context, "fortune", 2);
		} else {
			check(this.lastMessages(context).contains("out of"), "unexpected ending");
			this.closeTable(context);
			check(this.sum(context, stack -> stack.is(Items.GOLDEN_PICKAXE) && !stack.isEnchanted()) == 1, "the pickaxe was not cleared");
		}

		// All three together are rare, so this runs out of lapis: the tool has to come back clean.
		this.prepare(context, world, Map.of("minecraft:efficiency", 5, "minecraft:fortune", 3, "minecraft:unbreaking", 3), 300, "golden_pickaxe", "lapis_lazuli 12");
		this.startWithGear(context);
		this.waitUntilStopped(context, 3000);
		this.report(context, "gear, out of lapis");
		this.closeTable(context);
		check(this.sum(context, stack -> stack.is(Items.GOLDEN_PICKAXE) && !stack.isEnchanted()) == 1 || this.lastMessages(context).contains("Done"), "the pickaxe was not cleared");
	}

	private void gearIsRefused(ClientGameTestContext context, TestSingleplayerContext world) {
		this.expectRefusal(context, world, Map.of("minecraft:efficiency", 5), "diamond_pickaxe", "The best it can do is Efficiency IV");
		this.expectRefusal(context, world, Map.of("minecraft:sharpness", 1), "diamond_pickaxe", "can't put Sharpness I on");
		this.expectRefusal(context, world, Map.of("minecraft:fortune", 1, "minecraft:silk_touch", 1), "diamond_pickaxe", "at once");
		run(world, "setblock 1 103 0 air");
		this.expectRefusal(context, world, Map.of("minecraft:efficiency", 1), "diamond_pickaxe", "needs a grindstone");
	}

	private void expectRefusal(ClientGameTestContext context, TestSingleplayerContext world, Map<String, Integer> goals, String item, String expected) {
		this.prepare(context, world, goals, 100, item, "lapis_lazuli 64", "book 5");
		this.startWithGear(context);
		context.waitTicks(3);
		this.report(context, "refused");
		check(!context.computeOnClient(mc -> Engine.INSTANCE.isRunning()) && this.lastMessages(context).contains(expected), "should refuse: " + expected);
		check(this.sum(context, stack -> stack.is(Items.DIAMOND_PICKAXE) && !stack.isEnchanted()) == 1, "refused item changed");
	}

	/** The tool was given first, so it is in the first hotbar slot: slot 29 of the table's menu. */
	private void startWithGear(ClientGameTestContext context) {
		this.openTable(context);
		context.runOnClient(mc -> Compat.shiftClick(mc, mc.player.containerMenu, 29));
		context.waitTicks(10);
		if (!this.gearShot) {
			this.gearShot = true;
			context.takeScreenshot("gear");
		}
		this.pressStart(context);
	}

	private boolean gearShot;

	private void checkPickaxe(ClientGameTestContext context, String enchantment, int level) {
		check(this.sum(context, stack -> stack.is(Items.GOLDEN_PICKAXE) && stack.getDamageValue() == 5 && stack.getHoverName().getString().equals("Digger")
			&& level(stack, enchantment) >= level) == 1, "pickaxe lacks " + enchantment + " " + level + ", its name or its wear");
	}

	private int countLevel(ClientGameTestContext context, String enchantment, int level) {
		return this.sum(context, stack -> level(stack, enchantment) == level);
	}

	private static int level(ItemStack stack, String enchantment) {
		return EnchantmentHelper.getEnchantmentsForCrafting(stack).entrySet().stream()
			.filter(entry -> entry.getKey().unwrapKey().orElseThrow().identifier().getPath().equals(enchantment))
			.mapToInt(java.util.Map.Entry::getValue).max().orElse(0);
	}

	private void listAndStopControls(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of(), 100, "book 64", "lapis_lazuli 64");
		this.openTable(context);
		this.openMenu(context);
		context.takeScreenshot("menu");
		// First row of the list, in window pixels at the test's fixed GUI scale of 2.
		context.getInput().setCursorPos(100, 84);
		context.getInput().pressMouse(0);
		context.waitTicks(2);
		check(Config.get().goals.equals(Map.of("minecraft:aqua_affinity", 1)), "click did not select: " + Config.get().goals);
		context.getInput().pressMouse(1);
		context.waitTicks(2);
		check(Config.get().goals.isEmpty(), "right-click did not clear");
		context.getInput().setCursorPos(100, 252);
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

		// Second preset: BiS Sword (Smite).
		context.getInput().setCursorPos(500, 126);
		context.getInput().pressMouse(0);
		context.waitTicks(2);
		context.takeScreenshot("preset");
		check(Config.get().goals.equals(Map.of("minecraft:smite", 5, "minecraft:looting", 3, "minecraft:sweeping_edge", 3, "minecraft:fire_aspect", 2,
			"minecraft:unbreaking", 3, "minecraft:mending", 1)), "wrong preset: " + Config.get().goals);
		context.clickScreenButton("autoenchanter.menu.settings");
		context.waitTicks(3);
		context.takeScreenshot("settings");
		context.clickScreenButton("gui.done");
		context.waitForScreen(EnchanterScreen.class);
		context.clickScreenButton("autoenchanter.menu.clear");
		context.waitTicks(2);
		check(Config.get().goals.isEmpty(), "clear did not clear");
		context.clickScreenButton("gui.done");
		context.waitForScreen(EnchantmentScreen.class);
		context.waitTicks(2);
		context.takeScreenshot("table");

		context.runOnClient(mc -> {
			Config.get().goals.clear();
			Config.get().goals.put("minecraft:fortune", 3);
		});
		context.waitTicks(2);
		this.pressStart(context);
		context.waitTicks(40);
		context.clickScreenButton("autoenchanter.panel.stop");
		this.waitUntilStopped(context, 1000);
		this.report(context, "stop button");
		check(this.lastMessages(context).contains("Stopped. |") || this.lastMessages(context).contains("Done"), "stop button did not stop");

		this.prepare(context, world, Map.of("minecraft:fortune", 3), 100, "book 64", "lapis_lazuli 64");
		this.openTable(context);
		this.pressStart(context);
		context.waitTicks(3); // Before the first roll, so that a lucky book cannot end the run first.
		context.getInput().pressKey(com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE);
		this.waitUntilStopped(context, 100);
		this.report(context, "escape");
		check(this.lastMessages(context).contains("closed the screen"), "escape did not stop");
		check(this.booksInGame(context) == 64, "books lost on escape");
	}

	private void openMenu(ClientGameTestContext context) {
		context.getInput().setCursorPos(220, 96); // The Enchanted Book icon.
		context.waitTicks(2);
		context.getInput().pressMouse(0);
		context.waitForScreen(EnchanterScreen.class);
		context.waitTicks(1);
	}

	private void pressStart(ClientGameTestContext context) {
		this.openMenu(context);
		for (int tick = 0; tick < 200 && !context.tryClickScreenButton("autoenchanter.menu.start"); tick++) {
			context.waitTick();
		}
		context.waitTick();
	}

	private void presetsAreValid(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			EnchantOdds odds = EnchantOdds.forWorld(mc.level.registryAccess()).join();
			for (Preset preset : Preset.ALL) {
				var holders = preset.enchantments().stream().map(id -> java.util.Objects.requireNonNull(odds.entry(id), id).holder).toList();
				check(preset.goals(odds).size() == holders.size(), "duplicate in " + preset.key());
				for (var holder : holders) {
					check(holder.value().canEnchant(preset.iconStack()), preset.key() + " cannot have " + holder);
					for (var other : holders) {
						check(holder == other || net.minecraft.world.item.enchantment.Enchantment.areCompatible(holder, other), preset.key() + ": " + holder + " and " + other + " conflict");
					}
				}
				check(!net.minecraft.network.chat.Component.translatable("autoenchanter.preset." + preset.key()).getString().startsWith("autoenchanter"), "no name: " + preset.key());
			}
		});
	}

	/** Lapis that does not stack used to be moved back and forth forever. */
	private void oddLapisStacks(ClientGameTestContext context, TestSingleplayerContext world) {
		Map<String, Integer> rare = Map.of("minecraft:fortune", 3);
		this.expectStop(context, world, rare, 100, "out of lapis", "book 10", "lapis_lazuli 1", "lapis_lazuli[custom_name=\"Blue\"] 2");
		this.expectStop(context, world, rare, 100, "out of lapis", "book 10", "lapis_lazuli 2", "lapis_lazuli[custom_name=\"Blue\"] 5", "lapis_lazuli[custom_name=\"Azure\"] 1");
		check(this.count(context, Items.LAPIS_LAZULI) == 0 || this.lastMessages(context).contains("Done") || this.lastMessages(context).contains("offering"),
			"lapis left unused: " + this.count(context, Items.LAPIS_LAZULI));
	}

	private void fullInventory(ClientGameTestContext context, TestSingleplayerContext world) {
		Map<String, Integer> rare = Map.of("minecraft:fortune", 3);
		context.runOnClient(mc -> Config.get().keepMaxBooks = false); // A kept book would take the last slot.
		for (int free = 0; free <= 1; free++) {
			this.prepare(context, world, rare, 100, "book 64", "lapis_lazuli 4");
			for (int slot = 2; slot < 36 - free; slot++) {
				run(world, "item replace entity @p container." + slot + " with cobblestone 64");
			}
			context.waitTicks(3);
			this.openTable(context);
			this.pressStart(context);
			for (int tick = 0; tick < 6000 && context.computeOnClient(mc -> Engine.INSTANCE.isRunning()); tick++) {
				context.waitTick();
				if (tick % 5 == 0) {
					this.checkNothingDropped(world);
				}
			}
			context.waitTicks(5);
			this.report(context, "full inventory, " + free + " free");
			if (free == 0) {
				context.takeScreenshot("full");
			}
			String messages = this.lastMessages(context);
			check(messages.contains(free == 0 ? "inventory is full" : "lapis") || messages.contains("Done"), "wrong ending: " + messages);
			check(this.booksInGame(context) == 64, "books lost: " + this.booksInGame(context));
			this.checkNothingDropped(world);
		}
		context.runOnClient(mc -> Config.get().keepMaxBooks = true);
	}

	private void checkNothingDropped(TestSingleplayerContext world) {
		world.getServer().runOnServer(server -> server.overworld().getAllEntities().forEach(entity ->
			check(!(entity instanceof net.minecraft.world.entity.item.ItemEntity), "dropped on the ground: " + entity)));
	}

	private void presetIsRolled(ClientGameTestContext context, TestSingleplayerContext world) {
		Preset shield = Preset.ALL.stream().filter(preset -> preset.key().equals("shield")).findFirst().orElseThrow();
		Map<String, Integer> goals = context.computeOnClient(mc -> shield.goals(EnchantOdds.forWorld(mc.level.registryAccess()).join()));
		this.prepare(context, world, goals, 300, "book 64", "book 64", "lapis_lazuli 64", "lapis_lazuli 64", "lapis_lazuli 64");
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "BiS shield");
		check(this.lastMessages(context).contains("Still to get elsewhere: Mending"), "preset did not finish");
		check(this.countLevel(context, "unbreaking", 3) >= 1, "no Unbreaking III");
	}

	private void sourcesOfOtherBooks(ClientGameTestContext context, TestSingleplayerContext world) {
		this.expectSources(context, world, "minecraft:mending", 1, "Librarian", "vaults", "Fishing", "dungeons");
		String efficiency = context.computeOnClient(mc -> BookSources.of(EnchantOdds.forWorld(mc.level.registryAccess()).join()
			.entry("minecraft:efficiency"), 5).stream().map(net.minecraft.network.chat.Component::getString).toList().toString());
		for (String text : List.of("two Efficiency IV", "Librarian", "vaults", "dungeons")) {
			check(efficiency.contains(text), "Efficiency V should mention " + text);
		}
		check(!efficiency.contains("Fishing"), "level 30 loot cannot give Efficiency V");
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
		this.pressStart(context);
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
		this.pressStart(context);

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
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "recycling");
		String messages = this.lastMessages(context);
		check(messages.contains("Done") || messages.contains("out of"), "unexpected ending: " + messages);
		check(!messages.contains(" 0 books disenchanted"), "nothing was disenchanted");
		check(this.count(context, "mending") == 1, "the player's own book was ground");
		check(this.booksInGame(context) == 6, "books lost: " + this.booksInGame(context));
	}

	private void keepsOnlyMaxLevels(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			Config.get().keepMaxBooks = true;
			Config.get().alwaysKeep.clear();
			EnchantOdds odds = EnchantOdds.forWorld(mc.level.registryAccess()).join();
			Map<String, Integer> lowest = Map.of("protection", 4, "fortune", 3, "unbreaking", 3, "efficiency", 4, "sharpness", 4, "thorns", 2, "aqua_affinity", 1);
			lowest.forEach((name, keepFrom) -> {
				EnchantOdds.Entry entry = odds.entry("minecraft:" + name);
				for (int level = 1; level <= entry.maxLevel; level++) {
					check(Engine.INSTANCE.isWorthKeeping(odds, entry.holder, level) == level >= keepFrom, name + " " + level + " kept wrongly, or not at all");
				}
			});
		});
	}

	private void ownedBooksCount(ClientGameTestContext context, TestSingleplayerContext world) {
		// All there: nothing is rolled or used up, and no sources are listed.
		this.prepare(context, world, Map.of("minecraft:protection", 3, "minecraft:mending", 1), 100, "book 5", "lapis_lazuli 9",
			"enchanted_book[stored_enchantments={\"minecraft:protection\":4}]", "enchanted_book[stored_enchantments={\"minecraft:mending\":1}]");
		this.openTable(context);
		this.openMenu(context);
		context.waitTicks(10);
		context.takeScreenshot("owned");
		context.clickScreenButton("gui.done");
		context.waitForScreen(EnchantmentScreen.class);
		this.pressStart(context);
		this.waitUntilStopped(context, 200);
		this.report(context, "all owned");
		String messages = this.lastMessages(context);
		check(messages.contains("You already have every book") && !messages.contains("Get it from"), "owned books not recognized: " + messages);
		check(this.count(context, Items.LAPIS_LAZULI) == 9 && this.booksInGame(context) == 7, "something was used up");

		// One is there, at too low a level to count for the other: only that other one is rolled.
		this.prepare(context, world, Map.of("minecraft:mending", 1, "minecraft:fortune", 3), 100, "book 5", "lapis_lazuli 3",
			"enchanted_book[stored_enchantments={\"minecraft:mending\":1}]", "enchanted_book[stored_enchantments={\"minecraft:fortune\":2}]");
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 4000);
		this.report(context, "one owned");
		messages = this.lastMessages(context);
		check(messages.contains("You already have: Mending.") && (messages.contains("Still missing: Fortune III") || messages.contains("Got it: Fortune III")), "wrong goals: " + messages);
		check(this.booksInGame(context) == 7, "books lost");

		// Both halves are there: they are combined without rolling. The book in between must not be used, it would lose Silk Touch.
		run(world, "setblock -1 103 0 stone", "setblock -1 104 0 anvil");
		this.prepare(context, world, Map.of("minecraft:efficiency", 5), 100, "book 5", "lapis_lazuli 9",
			"enchanted_book[stored_enchantments={\"minecraft:efficiency\":4}]", "enchanted_book[stored_enchantments={\"minecraft:efficiency\":4,\"minecraft:silk_touch\":1}]",
			"enchanted_book[stored_enchantments={\"minecraft:efficiency\":4,\"minecraft:unbreaking\":3}]");
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 4000);
		this.report(context, "both halves owned");
		this.closeTable(context);
		check(this.countLevel(context, "efficiency", 5) == 1 && this.countLevel(context, "unbreaking", 3) == 1 && this.count(context, "silk_touch") == 1
			&& this.count(context, Items.LAPIS_LAZULI) == 9, "halves not combined: " + this.lastMessages(context));

		// One half is there: only one more is rolled.
		this.prepare(context, world, Map.of("minecraft:efficiency", 5), 300, "book 64", "lapis_lazuli 64", "lapis_lazuli 64", "lapis_lazuli 64",
			"enchanted_book[stored_enchantments={\"minecraft:efficiency\":4}]");
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "one half owned");
		this.closeTable(context);
		messages = this.lastMessages(context);
		check(this.countLevel(context, "efficiency", 5) == 1 && messages.contains(" 1 kept") || messages.contains("Aqua Affinity") || messages.contains("out of"), "half not used: " + messages);
		run(world, "setblock -1 104 0 air", "setblock -1 103 0 air");
	}

	/** Misses of a run that ended early are ground by the next one. */
	private void leftoversAreGround(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of("minecraft:fortune", 3), 200, "book 12", "lapis_lazuli 12",
			"enchanted_book[stored_enchantments={\"minecraft:sharpness\":1,\"minecraft:mending\":1}]");
		context.runOnClient(mc -> Config.get().keepMaxBooks = false);
		this.openTable(context);
		this.pressStart(context);
		context.waitFor(mc -> !Engine.INSTANCE.isRunning() || Engine.INSTANCE.rolled() >= 3, 4000);
		this.closeTable(context);
		int left = this.count(context, Items.ENCHANTED_BOOK) - 1;
		this.openTable(context);
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		this.report(context, "after " + left + " leftovers");
		context.runOnClient(mc -> Config.get().keepMaxBooks = true);
		String messages = this.lastMessages(context);
		this.closeTable(context);
		check(left > 0 || messages.contains("Done"), "nothing was left over");
		check(messages.contains("Done") || this.count(context, Items.ENCHANTED_BOOK) == 1, "misses left: " + this.count(context, Items.ENCHANTED_BOOK));
		check(this.count(context, "mending") == 1, "the player's own book was ground");
	}

	/** A second book in the grindstone used to block it for good. */
	private void grindstoneRecovers(ClientGameTestContext context, TestSingleplayerContext world) {
		this.prepare(context, world, Map.of("minecraft:fortune", 3), 200, "book 4", "lapis_lazuli 9",
			"enchanted_book[stored_enchantments={\"minecraft:sharpness\":1,\"minecraft:mending\":1}]");
		this.openTable(context);
		this.pressStart(context);
		context.waitFor(mc -> !Engine.INSTANCE.isRunning() || mc.screen instanceof net.minecraft.client.gui.screens.inventory.GrindstoneScreen, 4000);
		boolean jammed = world.getServer().computeOnServer(server -> {
			var player = server.getPlayerList().getPlayers().getFirst();
			var inventory = player.getInventory();
			for (int slot = 0; slot < 36; slot++) {
				if (player.containerMenu instanceof net.minecraft.world.inventory.GrindstoneMenu menu && inventory.getItem(slot).is(Items.ENCHANTED_BOOK)
					&& EnchantmentHelper.getEnchantmentsForCrafting(inventory.getItem(slot)).keySet().stream().anyMatch(e -> e.is(net.minecraft.world.item.enchantment.Enchantments.MENDING))) {
					menu.getSlot(1).set(inventory.removeItemNoUpdate(slot));
					return true;
				}
			}
			return false;
		});
		this.waitUntilStopped(context, 6000);
		this.report(context, "jammed grindstone (" + jammed + ")");
		String messages = this.lastMessages(context);
		check(jammed || messages.contains("Done"), "the grindstone was not jammed");
		check(messages.contains("out of lapis") || messages.contains("Done"), "did not recover: " + messages);
		check(this.count(context, "mending") == 1, "the player's own book was ground");
		check(this.booksInGame(context) == 5, "books lost: " + this.booksInGame(context));
	}

	/** Uses the real Inventory Profiles Next when it is loaded with -PextraMods. */
	private void shiftClicksBlocked(ClientGameTestContext context, TestSingleplayerContext world) {
		boolean real = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("inventoryprofilesnext");
		this.prepare(context, world, Map.of("minecraft:fortune", 3), 200, "cobblestone 5", "book 6", "lapis_lazuli 9", "lapis_lazuli[custom_name=\"Blue\"] 5",
			"enchanted_book[stored_enchantments={\"minecraft:sharpness\":1,\"minecraft:mending\":1}]");
		this.openTable(context);
		if (real) {
			context.runOnClient(mc -> {
				try {
					Class<?> type = Class.forName("org.anti_ad.mc.ipnext.event.LockSlotsHandler");
					Object handler = type.getField("INSTANCE").get(null);
					@SuppressWarnings("unchecked")
					Set<Integer> locked = (Set<Integer>) type.getMethod("getLockedInvSlotsStoredValue").invoke(handler);
					locked.add(0);
					check(LockedSlots.contains(0) && !LockedSlots.contains(1), "locked slots not recognized");
					// What clicking the locked cobblestone does.
					type.getMethod("setLastMouseClickSlot", net.minecraft.world.inventory.Slot.class).invoke(handler, mc.player.containerMenu.getSlot(29));
				} catch (ReflectiveOperationException e) {
					throw new AssertionError(e);
				}
			});
		} else {
			System.setProperty("autoenchanter.blockShiftClicks", "true");
		}
		context.runOnClient(mc -> {
			var menu = mc.player.containerMenu;
			Compat.shiftClick(mc, menu, 30);
			check(!menu.getSlot(0).hasItem(), "shift-clicks are not blocked");
		});
		this.pressStart(context);
		this.waitUntilStopped(context, 12000);
		System.clearProperty("autoenchanter.blockShiftClicks");
		this.report(context, "shift-clicks blocked by " + (real ? "Inventory Profiles Next" : "test"));
		String messages = this.lastMessages(context);
		int lapis = this.count(context, Items.LAPIS_LAZULI);
		check(messages.contains("Done") || messages.contains("out of lapis") && lapis == 0, lapis + " lapis left: " + messages);
		check(this.count(context, "mending") == 1, "the player's own book was ground");
		check(this.booksInGame(context) == 7, "books lost: " + this.booksInGame(context));
	}

	/** The server's corrections arrive late and briefly show an old state: nothing may get stuck, lost or ground by mistake. */
	private void worksWithDelay(ClientGameTestContext context, TestSingleplayerContext world) {
		for (int delay : new int[]{3, 6, 12}) {
			context.runOnClient(mc -> Lag.set(mc, 0));
			context.waitTicks(20);
			this.prepare(context, world, Map.of("minecraft:fortune", 3), 200, "book 6", "lapis_lazuli 9", "lapis_lazuli[custom_name=\"Blue\"] 9",
				"enchanted_book[stored_enchantments={\"minecraft:sharpness\":1,\"minecraft:mending\":1}]");
			context.runOnClient(mc -> Lag.set(mc, delay));
			context.waitTicks(30);
			this.openTable(context);
			context.waitTicks(2 * delay);
			this.pressStart(context);
			this.waitUntilStopped(context, 12000);
			context.waitTicks(3 * delay);
			this.report(context, "delay of " + delay + " ticks");
			String messages = this.lastMessages(context);
			boolean grindstoneOpen = context.computeOnClient(mc -> mc.screen instanceof net.minecraft.client.gui.screens.inventory.GrindstoneScreen);
			int lapis = this.count(context, Items.LAPIS_LAZULI);
			this.closeTable(context);
			context.waitTicks(3 * delay);
			check(!grindstoneOpen, "left at the grindstone");
			check(messages.contains("Done") || messages.contains("out of lapis") && lapis == 0, lapis + " lapis left: " + messages);
			check(this.count(context, "mending") == 1, "the player's own book was ground");
			check(this.booksInGame(context) == 7, "books lost: " + this.booksInGame(context));
		}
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
		this.pressStart(context);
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
		// Start is greyed out until the odds are known.
		context.waitFor(mc -> EnchantOdds.forWorld(mc.level.registryAccess()).isDone());
		context.waitTicks(2);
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

	/** Hands back whatever still lies in the table. */
	private void closeTable(ClientGameTestContext context) {
		context.runOnClient(mc -> {
			if (mc.screen != null) {
				mc.player.closeContainer();
			}
		});
		context.waitTicks(5);
	}

	/** Plain and enchanted books, including one still lying in the table. */
	private int booksInGame(ClientGameTestContext context) {
		this.closeTable(context);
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
