package dev.autoenchanter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.Util;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantable;
import net.minecraft.world.item.enchantment.Enchantment;

/**
 * Odds of getting each enchantment on a book, tool or armor piece, following EnchantmentMenu and EnchantmentHelper.
 *
 * <p>The menu cost of each button follows from the bookshelf count and is enumerated exactly. A cost then becomes a "power"
 * (cost plus a random bonus, +-15%), also exact. Which enchantments a power gives is sampled once per power. All inputs come
 * from the synced registry, so data packs that change enchantments are respected.
 */
public final class EnchantOdds {
	public static final int MAX_SHELVES = 15;
	public static final int BUTTONS = 3;
	private static final int SAMPLES = 20_000;
	private static final double SPREAD = 0.15;

	private static RegistryAccess cachedFor;
	private static CompletableFuture<EnchantOdds> cached;

	public static final class Entry {
		public final String id;
		public final Holder<Enchantment> holder;
		public final int maxLevel;
		/** Highest level an enchanting table can put on a book, or 0 if it never can. */
		public int bestTableLevel;
		private final int minLevel;
		private final int weight;
		private final int[] minCost;
		private final int[] maxCost;

		private Entry(String id, Holder<Enchantment> holder) {
			Enchantment enchantment = holder.value();
			this.id = id;
			this.holder = holder;
			this.minLevel = enchantment.getMinLevel();
			this.maxLevel = enchantment.getMaxLevel();
			this.weight = enchantment.getWeight();
			this.minCost = new int[this.maxLevel + 1];
			this.maxCost = new int[this.maxLevel + 1];
			for (int level = this.minLevel; level <= this.maxLevel; level++) {
				this.minCost[level] = enchantment.getMinCost(level);
				this.maxCost[level] = enchantment.getMaxCost(level);
			}
		}

		private int levelAt(int power) {
			for (int level = this.maxLevel; level >= this.minLevel; level--) {
				if (power >= this.minCost[level] && power <= this.maxCost[level]) {
					return level;
				}
			}
			return 0;
		}

		/** Whether two books from a table combine into this level. */
		public boolean fromTwoBooks(int level) {
			return this.bestTableLevel > 0 && level == this.bestTableLevel + 1 && level <= this.maxLevel;
		}

		/** Whether enchanting a book with 30 levels, as some loot does, can give exactly this level. */
		public boolean fromLevel30(int level) {
			for (int power = (int) Math.floor(31 * (1 - SPREAD)); power <= 31 * (1 + SPREAD); power++) {
				if (this.levelAt(power) == level) {
					return true;
				}
			}
			return false;
		}
	}

	/**
	 * What to expect from one roll.
	 *
	 * @param score how good this setup is; only meaningful compared to other scores for the same goals
	 * @param success chance that one roll yields a wanted book
	 * @param rerollButton button to press when no offer shows a wanted book
	 */
	public record Outlook(double score, double success, int rerollButton) {
		static final Outlook NONE = new Outlook(0, 0, 0);
	}

	/** What gets enchanted to change the offers when none is wanted. */
	public enum Reroll {
		/** The item itself, with the button that wastes the fewest levels. */
		CHEAP,
		/** The item itself, with the button likeliest to give something wanted anyway. */
		BEST,
		/** A plain book with the cheapest button, leaving the item alone. */
		SPARE_BOOK
	}

	/** Chances per menu cost of getting what is wanted. */
	public static final class GoalOdds {
		/** The preview shows something wanted, so this offer gets taken. */
		private final double[] shown;
		/** As above, and the result then has everything it must have. */
		private final double[] won;
		/** The preview shows something else, but the result has everything it must have. */
		private final double[] hidden;

		private GoalOdds(int size) {
			this.shown = new double[size];
			this.won = new double[size];
			this.hidden = new double[size];
		}

		/** Whether any table could ever do it. */
		public boolean possible() {
			for (int shelves = 0; shelves <= MAX_SHELVES; shelves++) {
				if (this.outlook(shelves, Integer.MAX_VALUE, Reroll.BEST).score > 0) {
					return true;
				}
			}
			return false;
		}

		public Outlook outlook(int shelves, int playerLevel, Reroll reroll) {
			double[] shownBy = new double[BUTTONS];
			double[] wonBy = new double[BUTTONS];
			double[] hiddenBy = new double[BUTTONS];
			double[] usable = new double[BUTTONS];
			double chance = 1.0 / (8 * (shelves + 1));
			for (int a = 1; a <= 8; a++) {
				for (int b = 0; b <= shelves; b++) {
					for (int button = 0; button < BUTTONS; button++) {
						int cost = cost(a + (shelves >> 1) + b, button, shelves);
						if (cost > button && cost <= playerLevel) {
							usable[button] += chance;
							shownBy[button] += chance * this.shown[cost];
							wonBy[button] += chance * this.won[cost];
							hiddenBy[button] += chance * this.hidden[cost];
						}
					}
				}
			}

			double noneShown = 1;
			double wonByPreview = 0;
			double levelsOnHit = 0;
			for (int button = 0; button < BUTTONS; button++) {
				levelsOnHit += noneShown * shownBy[button] * (button + 1);
				wonByPreview += noneShown * wonBy[button];
				noneShown *= 1 - shownBy[button];
			}

			Outlook best = Outlook.NONE;
			for (int button = 0; button < (reroll == Reroll.SPARE_BOOK ? 1 : BUTTONS); button++) {
				if (usable[button] <= 0) {
					continue;
				}
				double success = wonByPreview + (reroll == Reroll.SPARE_BOOK ? 0 : noneShown * hiddenBy[button]);
				// Each roll also costs lapis, a book and time, hence the extra 1.
				double effort = reroll == Reroll.BEST ? 1 : 1 + levelsOnHit + noneShown * (button + 1);
				double score = success * usable[button] / effort;
				if (score > best.score) {
					best = new Outlook(score, success, button);
				}
			}
			return best;
		}
	}

	/** Odds for enchanting one tool or armor piece itself. Its entries hold the best level a table can give that item. */
	public record Gear(EnchantOdds table, GoalOdds goals) {
	}

	private record GearKey(RegistryAccess registries, Item item, int enchantability, Map<String, Integer> goals) {
	}

	private static GearKey gearKey;
	private static CompletableFuture<Gear> gear;

	/** The enchantments a table can give. */
	private final List<Entry> entries = new ArrayList<>();
	/** Those, and the ones only found elsewhere, such as Mending. */
	private final List<Entry> allEntries = new ArrayList<>();
	private final Map<String, Entry> byId = new LinkedHashMap<>();
	/** [power][entry]: chance the preview shows this entry, and that the book has it. The level follows from the power. */
	private double[][] shown;
	private double[][] contained;
	/** [menu cost][power] */
	private double[][] powerOdds;

	private boolean[][] compatible;
	private int bonusRange;

	private EnchantOdds(RegistryAccess registries, ItemStack stack) {
		boolean isBook = stack.is(Items.BOOK);
		registries.lookupOrThrow(Registries.ENCHANTMENT).listElements().filter(holder -> !holder.is(EnchantmentTags.CURSE))
			.forEach(holder -> this.allEntries.add(new Entry(holder.key().identifier().toString(), holder)));
		this.allEntries.sort(Comparator.comparing(entry -> entry.holder.value().description().getString()));
		for (Entry entry : this.allEntries) {
			this.byId.put(entry.id, entry);
			if (entry.holder.is(EnchantmentTags.IN_ENCHANTING_TABLE) && (isBook || entry.holder.value().isPrimaryItem(stack))) {
				this.entries.add(entry);
			}
		}
		int count = this.entries.size();
		this.compatible = new boolean[count][count];
		for (int i = 0; i < count; i++) {
			for (int j = 0; j < count; j++) {
				this.compatible[i][j] = Enchantment.areCompatible(this.entries.get(i).holder, this.entries.get(j).holder);
			}
		}
		this.bonusRange = enchantability(stack) / 4 + 1;
	}

	private static int enchantability(ItemStack stack) {
		Enchantable enchantable = stack.get(DataComponents.ENCHANTABLE);
		return enchantable == null ? 0 : enchantable.value();
	}

	/** Odds for books in this world; computed once on a background thread. */
	public static synchronized CompletableFuture<EnchantOdds> forWorld(RegistryAccess registries) {
		if (cached == null || cachedFor != registries) {
			EnchantOdds odds = new EnchantOdds(registries, new ItemStack(Items.BOOK));
			cachedFor = registries;
			cached = CompletableFuture.supplyAsync(odds::computeBooks, Util.backgroundExecutor());
		}
		return cached;
	}

	/** Odds of one enchantment giving this item every goal at once. Keeps the last answer, as the panel asks again and again. */
	public static synchronized CompletableFuture<Gear> forGear(RegistryAccess registries, ItemStack stack, Map<String, Integer> goals) {
		GearKey key = new GearKey(registries, stack.getItem(), enchantability(stack), Map.copyOf(goals));
		if (gear == null || !key.equals(gearKey)) {
			EnchantOdds odds = new EnchantOdds(registries, stack);
			gearKey = key;
			gear = CompletableFuture.supplyAsync(() -> new Gear(odds, odds.computeGear(key.goals)), Util.backgroundExecutor());
		}
		return gear;
	}

	public List<Entry> entries() {
		return this.allEntries;
	}

	public Entry entry(String id) {
		return this.byId.get(id);
	}

	/** @param goals enchantment id to lowest acceptable level */
	public GoalOdds forGoals(Map<String, Integer> goals) {
		GoalOdds result = new GoalOdds(this.powerOdds.length);
		for (int cost = 1; cost < this.powerOdds.length; cost++) {
			double contains = 0;
			for (int power = 1; power < this.shown.length; power++) {
				double chance = this.powerOdds[cost][power];
				if (chance == 0) {
					continue;
				}
				for (int i = 0; i < this.entries.size(); i++) {
					Entry entry = this.entries.get(i);
					Integer wanted = goals.get(entry.id);
					if (wanted != null && entry.levelAt(power) >= wanted) {
						result.shown[cost] += chance * this.shown[power][i];
						contains += chance * this.contained[power][i];
					}
				}
			}
			result.won[cost] = result.shown[cost];
			result.hidden[cost] = Math.max(0, Math.min(1, contains) - result.shown[cost]);
		}
		return result;
	}

	/** Chance that enchanting at this menu cost gives everything wanted. */
	public static double chanceAtCost(GoalOdds odds, int cost) {
		return odds.won[cost] + odds.hidden[cost];
	}

	/** Chance that a book enchanted at this menu cost has the enchantment at this level or better. */
	public double chanceAtCost(String id, int level, int cost) {
		GoalOdds odds = this.forGoals(Map.of(id, level));
		return chanceAtCost(odds, cost);
	}

	private static int cost(int selected, int button, int shelves) {
		return switch (button) {
			case 0 -> Math.max(selected / 3, 1);
			case 1 -> selected * 2 / 3 + 1;
			default -> Math.max(selected, shelves * 2);
		};
	}

	private interface Sink {
		void accept(int power, int[] picked, int size);
	}

	private EnchantOdds computeBooks() {
		this.computePowers();
		this.shown = new double[this.powerOdds[0].length][this.entries.size()];
		this.contained = new double[this.powerOdds[0].length][this.entries.size()];
		this.sample(true, (power, picked, size) -> {
			for (int i = 0; i < size; i++) {
				this.contained[power][picked[i]] += 1.0 / SAMPLES;
				this.shown[power][picked[i]] += 1.0 / SAMPLES / size;
			}
		});
		return this;
	}

	private GoalOdds computeGear(Map<String, Integer> goals) {
		this.computePowers();
		int powers = this.powerOdds[0].length;
		double[] shownAt = new double[powers];
		double[] wonAt = new double[powers];
		double[] hiddenAt = new double[powers];
		this.sample(false, (power, picked, size) -> {
			int matches = 0;
			for (int i = 0; i < size; i++) {
				Entry entry = this.entries.get(picked[i]);
				Integer wanted = goals.get(entry.id);
				if (wanted != null && entry.levelAt(power) >= wanted) {
					matches++;
				}
			}
			double previewed = (double) matches / size / SAMPLES;
			shownAt[power] += previewed;
			if (matches == goals.size()) {
				wonAt[power] += previewed;
				hiddenAt[power] += 1.0 / SAMPLES - previewed;
			}
		});

		GoalOdds result = new GoalOdds(this.powerOdds.length);
		for (int cost = 1; cost < this.powerOdds.length; cost++) {
			for (int power = 1; power < powers; power++) {
				double chance = this.powerOdds[cost][power];
				result.shown[cost] += chance * shownAt[power];
				result.won[cost] += chance * wonAt[power];
				result.hidden[cost] += chance * hiddenAt[power];
			}
		}
		return result;
	}

	private void computePowers() {
		int maxCost = Math.max(8 + (MAX_SHELVES >> 1) + MAX_SHELVES, MAX_SHELVES * 2);
		int maxBase = maxCost + 1 + 2 * (this.bonusRange - 1);
		int maxPower = (int) Math.ceil(maxBase * (1 + SPREAD)) + 1;

		this.powerOdds = new double[maxCost + 1][maxPower + 1];
		for (int cost = 1; cost <= maxCost; cost++) {
			for (int a = 0; a < this.bonusRange; a++) {
				for (int b = 0; b < this.bonusRange; b++) {
					int base = cost + 1 + a + b;
					for (int power = 1; power <= maxPower; power++) {
						double from = power == 1 ? 0 : triangularCdf(((power - 0.5) / base - 1) / SPREAD);
						double to = triangularCdf(((power + 0.5) / base - 1) / SPREAD);
						this.powerOdds[cost][power] += (to - from) / (this.bonusRange * this.bonusRange);
					}
				}
			}
		}
		for (int power = 1; power <= maxPower; power++) {
			if (this.powerOdds[maxCost][power] > 0 || power < maxCost) {
				for (Entry entry : this.entries) {
					entry.bestTableLevel = Math.max(entry.bestTableLevel, entry.levelAt(power));
				}
			}
		}
	}

	/** Plays EnchantmentHelper.selectEnchantment many times for every power. */
	private void sample(boolean isBook, Sink sink) {
		int count = this.entries.size();
		SplittableRandom random = new SplittableRandom(26_1_2);
		boolean[] available = new boolean[count];
		int[] picked = new int[count];
		for (int power = 1; power < this.powerOdds[0].length; power++) {
			for (int sample = 0; sample < SAMPLES; sample++) {
				for (int i = 0; i < count; i++) {
					available[i] = this.entries.get(i).levelAt(power) > 0;
				}
				int size = 0;
				int remaining = power;
				int pick = this.pick(available, random);
				if (pick < 0) {
					break; // Nothing exists at this power.
				}
				picked[size++] = pick;
				while (random.nextInt(50) <= remaining) {
					for (int i = 0; i < count; i++) {
						available[i] &= this.compatible[pick][i];
					}
					pick = this.pick(available, random);
					if (pick < 0) {
						break;
					}
					picked[size++] = pick;
					remaining /= 2;
				}

				if (isBook && size > 1) {
					// Books lose one enchantment at random.
					int dropped = random.nextInt(size);
					picked[dropped] = picked[--size];
				}
				sink.accept(power, picked, size);
			}
		}
	}

	private int pick(boolean[] available, SplittableRandom random) {
		int total = 0;
		for (int i = 0; i < available.length; i++) {
			if (available[i]) {
				total += this.entries.get(i).weight;
			}
		}
		if (total == 0) {
			return -1;
		}
		int roll = random.nextInt(total);
		for (int i = 0; i < available.length; i++) {
			if (available[i] && (roll -= this.entries.get(i).weight) < 0) {
				return i;
			}
		}
		return -1;
	}

	/** CDF of the sum of two uniform [0,1) values minus 1. */
	private static double triangularCdf(double x) {
		if (x <= -1) {
			return 0;
		}
		if (x >= 1) {
			return 1;
		}
		return x < 0 ? (x + 1) * (x + 1) / 2 : 1 - (1 - x) * (1 - x) / 2;
	}
}
