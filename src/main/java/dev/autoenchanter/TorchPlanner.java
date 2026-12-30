package dev.autoenchanter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EnchantingTableBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Works out which gaps around the table to fill with torches to reach a given number of working bookshelves. */
public final class TorchPlanner {
	public record Edit(BlockPos pos, boolean place) {
	}

	/** The cheapest way to get one shelf count. */
	private record Choice(int changes, int mask) {
	}

	/** Gaps this plan may change, with the number of shelves behind each. */
	private record Gap(BlockPos pos, int shelves, boolean open) {
	}

	private static final int MAX_GAPS = 16;

	private final List<Gap> gaps = new ArrayList<>();
	/** Cheapest edits per capped shelf count; null where that count cannot be reached. */
	private final @Nullable Choice[] choices = new Choice[EnchantOdds.MAX_SHELVES + 1];
	public final int currentShelves;

	public TorchPlanner(LocalPlayer player, ClientLevel level, BlockPos table, Set<BlockPos> ownTorches, int torches, Config config) {
		Map<BlockPos, Integer> shelvesBehind = new LinkedHashMap<>();
		for (BlockPos offset : EnchantingTableBlock.BOOKSHELF_OFFSETS) {
			if (level.getBlockState(table.offset(offset)).is(BlockTags.ENCHANTMENT_POWER_PROVIDER)) {
				shelvesBehind.merge(table.offset(offset.getX() / 2, offset.getY(), offset.getZ() / 2), 1, Integer::sum);
			}
		}

		int fixed = 0;
		int current = 0;
		boolean mayEdit = config.useTorches && player.mayBuild();
		for (Map.Entry<BlockPos, Integer> entry : shelvesBehind.entrySet()) {
			BlockPos pos = entry.getKey();
			BlockState state = level.getBlockState(pos);
			boolean open = state.is(BlockTags.ENCHANTMENT_POWER_TRANSMITTER);
			boolean removable = isTorch(state) && (config.moveExistingTorches || ownTorches.contains(pos));
			boolean editable = mayEdit && this.gaps.size() < MAX_GAPS && player.isWithinBlockInteractionRange(pos, 0)
				&& (open ? placement(player, level, pos) != null : removable);
			if (open) {
				current += entry.getValue();
			}
			if (editable) {
				this.gaps.add(new Gap(pos, entry.getValue(), open));
			} else if (open) {
				fixed += entry.getValue();
			}
		}
		this.currentShelves = Math.min(current, EnchantOdds.MAX_SHELVES);

		for (int mask = 0; mask < 1 << this.gaps.size(); mask++) {
			int shelves = fixed;
			int placed = 0;
			for (int i = 0; i < this.gaps.size(); i++) {
				Gap gap = this.gaps.get(i);
				boolean edited = (mask & 1 << i) != 0;
				if (edited && gap.open) {
					placed++;
				}
				if (edited != gap.open) {
					shelves += gap.shelves;
				}
			}
			int changes = Integer.bitCount(mask);
			int capped = Math.min(shelves, EnchantOdds.MAX_SHELVES);
			if (placed <= torches && (this.choices[capped] == null || changes < this.choices[capped].changes)) {
				this.choices[capped] = new Choice(changes, mask);
			}
		}
	}

	public boolean canReach(int shelves) {
		return this.choices[shelves] != null;
	}

	public int changesFor(int shelves) {
		return this.choices[shelves].changes;
	}

	public List<Edit> editsFor(int shelves) {
		List<Edit> edits = new ArrayList<>();
		int mask = this.choices[shelves].mask;
		for (int i = 0; i < this.gaps.size(); i++) {
			if ((mask & 1 << i) != 0) {
				edits.add(new Edit(this.gaps.get(i).pos, this.gaps.get(i).open));
			}
		}
		return edits;
	}

	public static boolean isTorch(BlockState state) {
		return state.getBlock() instanceof TorchBlock;
	}

	public static boolean isTorch(ItemStack stack) {
		return stack.getItem() instanceof BlockItem item && item.getBlock() instanceof TorchBlock;
	}

	/** Where to click to put a torch at this position, or null if it cannot hold one. */
	public static @Nullable BlockHitResult placement(LocalPlayer player, ClientLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (!state.canBeReplaced() || !state.getFluidState().isEmpty()) {
			return null;
		}
		BlockPos below = pos.below();
		if (Block.canSupportCenter(level, below, Direction.UP) && clickable(player, level, below)) {
			return hit(below, Direction.UP);
		}
		for (Direction side : Direction.Plane.HORIZONTAL) {
			BlockPos wall = pos.relative(side);
			if (level.getBlockState(wall).isFaceSturdy(level, wall, side.getOpposite()) && clickable(player, level, wall)) {
				return hit(wall, side.getOpposite());
			}
		}
		return null;
	}

	/** Clicking a chest or similar would open it instead. */
	private static boolean clickable(LocalPlayer player, ClientLevel level, BlockPos pos) {
		return player.isWithinBlockInteractionRange(pos, 0) && level.getBlockState(pos).getMenuProvider(level, pos) == null;
	}

	public static BlockHitResult hit(BlockPos pos, Direction face) {
		return new BlockHitResult(Vec3.atCenterOf(pos).add(face.getUnitVec3().scale(0.5)), face, pos, false);
	}
}
