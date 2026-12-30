package dev.autoenchanter.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ClickType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Blocks shift-clicks on demand, like some inventory mods do. */
@Mixin(MultiPlayerGameMode.class)
abstract class BlockShiftClicksMixin {
	@Inject(method = "handleInventoryMouseClick", at = @At("HEAD"), cancellable = true)
	private void block(int containerId, int slot, int button, ClickType type, Player player, CallbackInfo info) {
		if (type == ClickType.QUICK_MOVE && Boolean.getBoolean("autoenchanter.blockShiftClicks")) {
			info.cancel();
		}
	}
}
