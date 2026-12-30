package dev.autoenchanter;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.lang.reflect.Field;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;

/** Makes everything the server sends arrive some ticks late, like on a distant server. */
final class Lag extends ChannelInboundHandlerAdapter {
	private record Held(long due, ChannelHandlerContext context, Object message) {
	}

	private static final ConcurrentLinkedQueue<Held> QUEUE = new ConcurrentLinkedQueue<>();
	private static volatile long now;
	private static volatile int ticks;
	private static boolean installed;

	static void set(Minecraft mc, int delay) {
		ticks = delay;
		if (installed) {
			return;
		}
		installed = true;
		Connection connection = mc.getConnection().getConnection();
		try {
			for (Field field : Connection.class.getDeclaredFields()) {
				if (field.getType() == Channel.class) {
					field.setAccessible(true);
					((Channel) field.get(connection)).pipeline().addBefore("packet_handler", "autoenchanter_lag", new Lag());
				}
			}
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
		ClientTickEvents.START_CLIENT_TICK.register(client -> {
			now++;
			for (Held held = QUEUE.peek(); held != null && held.due <= now; held = QUEUE.peek()) {
				Held next = QUEUE.poll();
				next.context.executor().execute(() -> next.context.fireChannelRead(next.message));
			}
		});
	}

	@Override
	public void channelRead(ChannelHandlerContext context, Object message) {
		QUEUE.add(new Held(now + ticks, context, message));
	}
}
