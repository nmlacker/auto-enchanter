package dev.autoenchanter;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;

public final class AutoEnchanterClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			if (level.isClientSide() && level.getBlockState(hit.getBlockPos()).is(Blocks.ENCHANTING_TABLE)) {
				Engine.INSTANCE.tableUsed(hit.getBlockPos());
			}
			return InteractionResult.PASS;
		});
		ClientTickEvents.END_CLIENT_TICK.register(Engine.INSTANCE::tick);
		ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
			if (screen instanceof EnchantmentScreen table) {
				TablePanel.addTo(mc, table, width, height);
			}
		});
	}
}
