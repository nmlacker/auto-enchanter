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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantable;
import net.minecraft.world.item.enchantment.Enchantment;

/**
 * Odds of getting each enchantment on a book, following EnchantmentMenu and EnchantmentHelper.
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

	/** Chance per menu cost that a book is wanted: by its preview, and hidden behind a different preview. */
	public static final class GoalOdds {
		private final double[] shown;
		private final double[] hidden;

		private GoalOdds(int size) {
			this.shown = new double[size];
			this.hidden = new double[size];
		}

		public Outlook outlook(int shelves, int playerLevel, boolean cheapRerolls) {
			double[] shownBy = new double[BUTTONS];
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
							hiddenBy[button] += chance * this.hidden[cost];
						}
					}
				}
			}

			double noneShown = 1;
			double levelsOnHit = 0;
			for (int button = 0; button < BUTTONS; button++) {
				levelsOnHit += noneShown * shownBy[button] * (button + 1);
				noneShown *= 1 - shownBy[button];
			}

			Outlook best = Outlook.NONE;
			for (int button = 0; button < BUTTONS; button++) {
				if (usable[button] <= 0) {
					continue;
				}
				double success = 1 - noneShown + noneShown * hiddenBy[button];
				// Each roll also costs lapis, a book and time, hence the extra 1.
				double effort = cheapRerolls ? 1 + levelsOnHit + noneShown * (button + 1) : 1;
				double score = success * usable[button] / effort;
				if (score > best.score) {
					best = new Outlook(score, success, button);
				}
			}
			return best;
		}
	}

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

	private EnchantOdds() {
	}

	/** Odds for this world; computed once on a background thread. */
	public static synchronized CompletableFuture<EnchantOdds> forWorld(RegistryAccess registries) {
		if (cached == null || cachedFor != registries) {
			EnchantOdds odds = new EnchantOdds();
			registries.lookupOrThrow(Registries.ENCHANTMENT).listElements().filter(holder -> !holder.is(EnchantmentTags.CURSE))
				.forEach(holder -> odds.allEntries.add(new Entry(holder.key().identifier().toString(), holder)));
			odds.allEntries.sort(Comparator.comparing(entry -> entry.holder.value().description().getString()));
			odds.allEntries.forEach(entry -> {
				odds.byId.put(entry.id, entry);
				if (entry.holder.is(EnchantmentTags.IN_ENCHANTING_TABLE)) {
					odds.entries.add(entry);
				}
			});

			int count = odds.entries.size();
			boolean[][] compatible = new boolean[count][count];
			for (int i = 0; i < count; i++) {
				for (int j = 0; j < count; j++) {
					compatible[i][j] = Enchantment.areCompatible(odds.entries.get(i).holder, odds.entries.get(j).holder);
				}
			}
			Enchantable enchantable = new ItemStack(Items.BOOK).get(DataComponents.ENCHANTABLE);
			int bonusRange = enchantable == null ? 1 : enchantable.value() / 4 + 1;
			cachedFor = registries;
			cached = CompletableFuture.supplyAsync(() -> odds.compute(compatible, bonusRange), Util.backgroundExecutor());
		}
		return cached;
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
			result.hidden[cost] = Math.max(0, Math.min(1, contains) - result.shown[cost]);
		}
		return result;
	}

	/** Chance that a book enchanted at this menu cost has the enchantment at this level or better. */
	public double chanceAtCost(String id, int level, int cost) {
		GoalOdds odds = this.forGoals(Map.of(id, level));
		return odds.shown[cost] + odds.hidden[cost];
	}

	private static int cost(int selected, int button, int shelves) {
		return switch (button) {
			case 0 -> Math.max(selected / 3, 1);
			case 1 -> selected * 2 / 3 + 1;
			default -> Math.max(selected, shelves * 2);
		};
	}

	private EnchantOdds compute(boolean[][] compatible, int bonusRange) {
		int maxCost = Math.max(8 + (MAX_SHELVES >> 1) + MAX_SHELVES, MAX_SHELVES * 2);
		int maxBase = maxCost + 1 + 2 * (bonusRange - 1);
		int maxPower = (int) Math.ceil(maxBase * (1 + SPREAD)) + 1;

		this.powerOdds = new double[maxCost + 1][maxPower + 1];
		for (int cost = 1; cost <= maxCost; cost++) {
			for (int a = 0; a < bonusRange; a++) {
				for (int b = 0; b < bonusRange; b++) {
					int base = cost + 1 + a + b;
					for (int power = 1; power <= maxPower; power++) {
						double from = power == 1 ? 0 : triangularCdf(((power - 0.5) / base - 1) / SPREAD);
						double to = triangularCdf(((power + 0.5) / base - 1) / SPREAD);
						this.powerOdds[cost][power] += (to - from) / (bonusRange * bonusRange);
					}
				}
			}
		}

		int count = this.entries.size();
		this.shown = new double[maxPower + 1][count];
		this.contained = new double[maxPower + 1][count];
		SplittableRandom random = new SplittableRandom(26_1_2);
		boolean[] available = new boolean[count];
		int[] picked = new int[count];
		for (int power = 1; power <= maxPower; power++) {
			boolean reachable = this.powerOdds[maxCost][power] > 0;
			boolean any = false;
			for (int i = 0; i < count; i++) {
				Entry entry = this.entries.get(i);
				int level = entry.levelAt(power);
				any |= level > 0;
				if (reachable || power < maxCost) {
					entry.bestTableLevel = Math.max(entry.bestTableLevel, level);
				}
			}
			if (!any) {
				continue;
			}

			for (int sample = 0; sample < SAMPLES; sample++) {
				for (int i = 0; i < count; i++) {
					available[i] = this.entries.get(i).levelAt(power) > 0;
				}
				int size = 0;
				int remaining = power;
				int pick = this.pick(available, random);
				picked[size++] = pick;
				while (random.nextInt(50) <= remaining) {
					for (int i = 0; i < count; i++) {
						available[i] &= compatible[pick][i];
					}
					pick = this.pick(available, random);
					if (pick < 0) {
						break;
					}
					picked[size++] = pick;
					remaining /= 2;
				}

				if (size > 1) {
					// Books lose one enchantment at random.
					int dropped = random.nextInt(size);
					picked[dropped] = picked[--size];
				}
				for (int i = 0; i < size; i++) {
					this.contained[power][picked[i]] += 1.0 / SAMPLES;
					this.shown[power][picked[i]] += 1.0 / SAMPLES / size;
				}
			}
		}
		return this;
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
