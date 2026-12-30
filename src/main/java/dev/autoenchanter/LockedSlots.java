package dev.autoenchanter;

import java.lang.reflect.Method;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/** Inventory slots the player locked with Inventory Profiles Next. The mod takes no books or lapis from those. */
final class LockedSlots {
	private static @Nullable Object handler;
	private static @Nullable Method isSlotLocked;

	static {
		if (FabricLoader.getInstance().isModLoaded("inventoryprofilesnext")) {
			try {
				Class<?> type = Class.forName("org.anti_ad.mc.ipnext.event.LockSlotsHandler");
				isSlotLocked = type.getMethod("isSlotLocked", int.class);
				handler = type.getField("INSTANCE").get(null);
			} catch (ReflectiveOperationException | LinkageError e) {
				isSlotLocked = null; // Another version of that mod: treat every slot as unlocked.
			}
		}
	}

	private LockedSlots() {
	}

	static boolean contains(int inventorySlot) {
		try {
			return isSlotLocked != null && (boolean) isSlotLocked.invoke(handler, inventorySlot);
		} catch (ReflectiveOperationException e) {
			return false;
		}
	}
}
