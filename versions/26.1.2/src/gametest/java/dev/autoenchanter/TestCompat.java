package dev.autoenchanter;

import java.lang.reflect.Field;
import java.util.List;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;

/** Test helpers that differ between game versions. */
final class TestCompat {
	static void waitForChunks(TestSingleplayerContext world) {
		world.getClientLevel().waitForChunksRender();
	}

	/** The chat has no public accessor. */
	static String recentMessages() {
		try {
			Field field = ChatComponent.class.getDeclaredField("allMessages");
			field.setAccessible(true);
			List<?> messages = (List<?>) field.get(Minecraft.getInstance().gui.getChat());
			return messages.reversed().stream().map(message -> ((GuiMessage) message).content().getString())
				.map(text -> text.replace("[Auto Enchanter] ", "")).collect(Collectors.joining(" | "));
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}
}
