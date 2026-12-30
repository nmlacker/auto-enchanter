package dev.autoenchanter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Best-in-slot presets. Clicking one replaces the goals, clicking it again clears them. */
final class PresetListWidget extends ScrollList<Preset> {
	private final CompletableFuture<EnchantOdds> odds;
	private final Map<String, Integer> goals;
	private final Runnable onChange;

	PresetListWidget(int x, int y, int width, int height, CompletableFuture<EnchantOdds> odds, Map<String, Integer> goals, Runnable onChange) {
		super(x, y, width, height, Component.translatable("autoenchanter.menu.presets"), 18);
		this.odds = odds;
		this.goals = goals;
		this.onChange = onChange;
	}

	@Override
	protected List<Preset> rows() {
		return this.odds.isDone() ? Preset.ALL : List.of();
	}

	@Override
	protected boolean isSelected(Preset preset) {
		return this.goals.equals(preset.goals(this.odds.join()));
	}

	@Override
	protected void clickRow(Preset preset, int button) {
		boolean clear = button == 1 || this.isSelected(preset);
		this.goals.clear();
		if (!clear) {
			this.goals.putAll(preset.goals(this.odds.join()));
		}
		this.onChange.run();
	}

	@Override
	protected void drawRow(Font font, Preset preset, int left, int y, int right) {
		this.item(preset.iconStack(), left - 1, y + 1);
		Component name = Component.translatable("autoenchanter.preset." + preset.key());
		this.text(font, trim(font, name, right - left - 20), left + 19, y + 5, this.isSelected(preset) ? 0xFFFFE066 : 0xFFD0D0D0);
	}

	@Override
	protected List<FormattedCharSequence> tooltipFor(Font font, Preset preset) {
		List<Component> text = new ArrayList<>();
		text.add(Component.translatable("autoenchanter.preset." + preset.key()).withStyle(ChatFormatting.GOLD));
		preset.goals(this.odds.join()).forEach((id, level) -> {
			EnchantOdds.Entry entry = this.odds.join().entry(id);
			Component name = Engine.name(entry, level);
			text.add(level <= entry.bestTableLevel ? name.copy().withStyle(ChatFormatting.GRAY)
				: entry.fromTwoBooks(level) ? Component.translatable("autoenchanter.preset.two_books", name).withStyle(ChatFormatting.GRAY)
				: Component.translatable("autoenchanter.preset.elsewhere", name).withStyle(ChatFormatting.GOLD));
		});
		return wrap(font, text);
	}
}
