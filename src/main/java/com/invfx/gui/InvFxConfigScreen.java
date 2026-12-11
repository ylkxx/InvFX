package com.invfx.gui;

import com.invfx.audio.AudioEngine;
import com.invfx.audio.JavaSoundCapture;
import com.invfx.audio.WasapiLoopbackCapture;
import com.invfx.config.InvFxConfig;
import com.invfx.media.MediaManager;
import com.invfx.render.EqualizerRenderer;
import com.invfx.render.Gfx;
import com.invfx.spotify.SpotifyAuth;
import com.invfx.spotify.SpotifyBridge;
import com.invfx.spotify.SpotifyCanvas;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** In-game settings: three tabs (Background / Window / Equalizer) with a live preview behind. */
public class InvFxConfigScreen extends Screen {
	private enum Tab { BACKGROUND, WINDOW, EQUALIZER, SPOTIFY }

	private static Tab lastTab = Tab.BACKGROUND;
	private static final int[] VIDEO_HEIGHTS = {360, 480, 540, 720, 1080};

	private final @Nullable Screen parent;
	private Tab tab = lastTab;
	private String appliedMediaKey;

	// layout
	private int left, right, colW, top, rowH;
	private int panelX0, panelY0, panelX1, panelY1;
	private int previewY0, previewY1;

	/** Texts drawn by the screen itself (labels above fields). */
	private record Label(Component text, int x, int y) {
	}

	/** Small color squares next to hex fields. */
	private record Swatch(IntSupplier color, int x, int y) {
	}

	private final List<Label> labels = new ArrayList<>();
	private final List<Swatch> swatches = new ArrayList<>();
	private int statusY = -1;
	private int audioStatusY = -1;
	private int spotifyStatusY = -1;
	private int canvasStatusY = -1;
	private Button spotifyLoginButton;

	public InvFxConfigScreen(@Nullable Screen parent) {
		super(Component.translatable("invfx.config.title"));
		this.parent = parent;
		this.appliedMediaKey = mediaKey();
	}

	private static String mediaKey() {
		InvFxConfig c = InvFxConfig.get();
		return MediaManager.normalize(c.backgroundSource) + "|" + c.ffmpegPath + "|" + c.videoLoop + "|" + c.videoMaxHeight;
	}

	private void applyMedia() {
		InvFxConfig.get().sanitize();
		MediaManager.reload();
		appliedMediaKey = mediaKey();
	}

	// ================================================================== init

	@Override
	protected void init() {
		labels.clear();
		swatches.clear();
		statusY = -1;
		audioStatusY = -1;
		spotifyStatusY = -1;
		canvasStatusY = -1;
		spotifyLoginButton = null;

		colW = Math.min(200, (this.width - 30) / 2);
		left = this.width / 2 - colW - 5;
		right = this.width / 2 + 5;

		// tabs
		Tab[] tabs = Tab.values();
		int tabW = Math.min(110, (2 * colW + 10 - 4 * (tabs.length - 1)) / tabs.length);
		int tabsX = this.width / 2 - (tabW * tabs.length + 4 * (tabs.length - 1)) / 2;
		for (int i = 0; i < tabs.length; i++) {
			Tab t = tabs[i];
			Button b = Button.builder(Component.translatable("invfx.tab." + t.name().toLowerCase(Locale.ROOT)), btn -> switchTab(t))
					.bounds(tabsX + i * (tabW + 4), 24, tabW, 20).build();
			b.active = t != tab;
			addRenderableWidget(b);
		}

		top = 52;
		int rows = switch (tab) {
			case BACKGROUND -> 9;
			case WINDOW -> 5;
			case EQUALIZER -> 9;
			case SPOTIFY -> 6;
		};
		int available = this.height - top - 34 - (tab == Tab.EQUALIZER ? 36 : 0);
		rowH = Math.max(21, Math.min(24, available / rows));

		switch (tab) {
			case BACKGROUND -> initBackground();
			case WINDOW -> initWindow();
			case EQUALIZER -> initEqualizer();
			case SPOTIFY -> initSpotify();
		}

		panelX0 = left - 6;
		panelX1 = right + colW + 6;
		panelY0 = top - 6;
		panelY1 = top + rows * rowH + 2;
		previewY0 = panelY1 + 4;
		previewY1 = this.height - 32;

		addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
				.bounds(this.width / 2 - 100, this.height - 26, 200, 20).build());
	}

	private void switchTab(Tab t) {
		tab = t;
		lastTab = t;
		rebuildWidgets();
	}

	private int rowY(int row) {
		return top + row * rowH;
	}

	private int colX(int col) {
		return col == 0 ? left : right;
	}

	private <T extends AbstractWidget> T place(T w, int col, int row) {
		w.setX(colX(col));
		w.setY(rowY(row));
		w.setWidth(colW);
		addRenderableWidget(w);
		return w;
	}

	// ================================================================== tabs

	private void initBackground() {
		InvFxConfig c = InvFxConfig.get();
		int fullW = colW * 2 + 10;

		// row 0: source field + browse + apply
		int btnW = 64;
		int fieldW = fullW - 2 * (btnW + 4);
		labels.add(new Label(Component.translatable("invfx.bg.source"), left, rowY(0) - 1));
		EditBox source = new EditBox(this.font, left, rowY(0) + 9, fieldW, 14, Component.translatable("invfx.bg.source"));
		source.setMaxLength(2048);
		source.setValue(c.backgroundSource);
		source.setHint(Component.translatable("invfx.bg.source.hint"));
		source.setResponder(v -> c.backgroundSource = v);
		addRenderableWidget(source);

		Button browse = Button.builder(Component.translatable("invfx.bg.browse"), b -> {
			if (FileDialogs.isSupported()) {
				FileDialogs.openMediaFile(Component.translatable("invfx.bg.browse.title").getString(), path ->
						Minecraft.getInstance().execute(() -> {
							c.backgroundSource = path;
							source.setValue(path);
							applyMedia();
						}));
			}
		}).bounds(left + fieldW + 4, rowY(0) + 7, btnW, 18).build();
		browse.setTooltip(Tooltip.create(Component.translatable(FileDialogs.isSupported() ? "invfx.bg.browse.tooltip" : "invfx.bg.browse.unsupported")));
		addRenderableWidget(browse);

		addRenderableWidget(Button.builder(Component.translatable("invfx.bg.apply"), b -> applyMedia())
				.bounds(left + fieldW + btnW + 8, rowY(0) + 7, btnW, 18).build());

		// row 1: status line (drawn in extractRenderState)
		statusY = rowY(1) + 8;

		place(cycle("invfx.bg.builtin", InvFxConfig.BuiltinBackground.values(), () -> c.builtinBackground, v -> c.builtinBackground = v), 0, 2);
		place(cycle("invfx.bg.area", InvFxConfig.BackgroundArea.values(), () -> c.backgroundArea, v -> c.backgroundArea = v), 1, 2);

		place(cycle("invfx.bg.fit", InvFxConfig.Fit.values(), () -> c.fit, v -> c.fit = v), 0, 3);
		place(percent("invfx.bg.opacity", () -> c.backgroundOpacity, v -> c.backgroundOpacity = v), 1, 3);

		place(percent("invfx.bg.dim", () -> c.backgroundDim, v -> c.backgroundDim = v), 0, 4);
		place(new SliderWidget(0, 0, colW, 20, 0.25, 3.0, 0.05, () -> c.gifSpeed, v -> c.gifSpeed = (float) v,
				v -> label("invfx.bg.gif_speed", String.format(Locale.ROOT, "%.2fx", v))), 1, 4);

		place(toggle("invfx.bg.video_loop", () -> c.videoLoop, v -> c.videoLoop = v), 0, 5);
		place(Button.builder(videoQualityLabel(c.videoMaxHeight), b -> {
			int idx = 0;
			for (int i = 0; i < VIDEO_HEIGHTS.length; i++) if (VIDEO_HEIGHTS[i] == c.videoMaxHeight) idx = i;
			c.videoMaxHeight = VIDEO_HEIGHTS[(idx + 1) % VIDEO_HEIGHTS.length];
			b.setMessage(videoQualityLabel(c.videoMaxHeight));
		}).bounds(0, 0, colW, 20).build(), 1, 5);

		colorField("invfx.bg.color_a", () -> c.builtinColorA, v -> c.builtinColorA = v, 0, 6);
		colorField("invfx.bg.color_b", () -> c.builtinColorB, v -> c.builtinColorB = v, 1, 6);

		// row 7-8: ffmpeg path
		labels.add(new Label(Component.translatable("invfx.bg.ffmpeg"), left, rowY(7) + 3));
		EditBox ffmpeg = new EditBox(this.font, left, rowY(7) + 13, fullW, 14, Component.translatable("invfx.bg.ffmpeg"));
		ffmpeg.setMaxLength(1024);
		ffmpeg.setValue(c.ffmpegPath);
		ffmpeg.setResponder(v -> c.ffmpegPath = v.isBlank() ? "ffmpeg" : v.trim());
		addRenderableWidget(ffmpeg);
		labels.add(new Label(Component.translatable("invfx.bg.drop_hint"), left, rowY(8) + 10));
	}

	private Component videoQualityLabel(int h) {
		return label("invfx.bg.video_quality", h + "p");
	}

	private void initWindow() {
		InvFxConfig c = InvFxConfig.get();
		place(toggle("invfx.win.enabled", () -> c.enabled, v -> c.enabled = v), 0, 0);
		place(cycle("invfx.win.apply_to", InvFxConfig.ApplyTo.values(), () -> c.applyTo, v -> c.applyTo = v), 1, 0);

		place(toggle("invfx.win.creative", () -> c.includeCreative, v -> c.includeCreative = v), 0, 1);
		place(toggle("invfx.win.gear", () -> c.showGearButton, v -> c.showGearButton = v), 1, 1);

		place(percent("invfx.win.opacity", () -> c.windowOpacity, v -> c.windowOpacity = v), 0, 2);
		place(toggle("invfx.win.fade", () -> c.fadeIn, v -> c.fadeIn = v), 1, 2);

		colorField("invfx.win.tint", () -> c.windowTint, v -> c.windowTint = v, 0, 3);
		place(cycle("invfx.win.slots", InvFxConfig.SlotStyle.values(), () -> c.slotStyle, v -> c.slotStyle = v), 1, 3);

		colorField("invfx.win.accent", () -> c.accentColor, v -> c.accentColor = v, 0, 4);
		place(percent("invfx.win.slot_fill", () -> c.slotFillOpacity, v -> c.slotFillOpacity = v), 1, 4);
	}

	private void initEqualizer() {
		InvFxConfig c = InvFxConfig.get();
		place(toggle("invfx.eq.enabled", () -> c.eqEnabled, v -> c.eqEnabled = v), 0, 0);
		place(cycle("invfx.eq.style", InvFxConfig.EqStyle.values(), () -> c.eqStyle, v -> c.eqStyle = v), 1, 0);

		place(cycle("invfx.eq.position", InvFxConfig.EqPosition.values(), () -> c.eqPosition, v -> c.eqPosition = v), 0, 1);
		place(cycle("invfx.eq.color_mode", InvFxConfig.EqColorMode.values(), () -> c.eqColorMode, v -> c.eqColorMode = v), 1, 1);

		place(intSlider("invfx.eq.bars", 8, 128, 1, () -> c.eqBars, v -> c.eqBars = v, ""), 0, 2);
		place(intSlider("invfx.eq.height", 8, 200, 1, () -> c.eqHeight, v -> c.eqHeight = v, " px"), 1, 2);

		place(intSlider("invfx.eq.gap", 0, 4, 1, () -> c.eqGap, v -> c.eqGap = v, " px"), 0, 3);
		place(percent("invfx.eq.opacity", () -> c.eqOpacity, v -> c.eqOpacity = v), 1, 3);

		place(new SliderWidget(0, 0, colW, 20, 0.2, 4.0, 0.05, () -> c.eqGain, v -> c.eqGain = (float) v,
				v -> label("invfx.eq.gain", String.format(Locale.ROOT, "%.2fx", v))), 0, 4);
		place(new SliderWidget(0, 0, colW, 20, 0.0, 0.95, 0.01, () -> c.eqSmoothing, v -> c.eqSmoothing = (float) v,
				v -> label("invfx.eq.smoothing", Math.round(v * 100) + "%")), 1, 4);

		place(toggle("invfx.eq.peaks", () -> c.eqPeaks, v -> c.eqPeaks = v), 0, 5);
		place(cycle("invfx.eq.source", InvFxConfig.AudioSourceType.values(), () -> c.audioSource, v -> c.audioSource = v), 1, 5);

		colorField("invfx.eq.color1", () -> c.eqColor1, v -> c.eqColor1 = v, 0, 6);
		colorField("invfx.eq.color2", () -> c.eqColor2, v -> c.eqColor2 = v, 1, 6);

		// row 7: input device name
		labels.add(new Label(Component.translatable("invfx.eq.device"), left, rowY(7) - 1));
		EditBox device = new EditBox(this.font, left, rowY(7) + 9, colW * 2 + 10, 14, Component.translatable("invfx.eq.device"));
		device.setMaxLength(256);
		device.setValue(c.inputDevice);
		device.setHint(Component.translatable("invfx.eq.device.hint"));
		device.setResponder(v -> c.inputDevice = v.trim());
		List<String> inputs = JavaSoundCapture.inputDevices();
		List<String> outputs = WasapiLoopbackCapture.outputDevices();
		device.setTooltip(Tooltip.create(Component.translatable("invfx.eq.device.list",
				outputs.isEmpty() ? "-" : String.join("\n", outputs),
				inputs.isEmpty() ? "-" : String.join("\n", inputs))));
		addRenderableWidget(device);
		audioStatusY = rowY(8) + 8;
	}

	private void initSpotify() {
		InvFxConfig c = InvFxConfig.get();
		place(toggle("invfx.sp.enabled", () -> c.spotifyEnabled, v -> c.spotifyEnabled = v), 0, 0);
		place(toggle("invfx.sp.cover_bg", () -> c.spotifyCoverBackground, v -> c.spotifyCoverBackground = v), 1, 0);
		place(toggle("invfx.sp.panel", () -> c.spotifyPanel, v -> c.spotifyPanel = v), 0, 1);
		place(intSlider("invfx.sp.blur", 0, 20, 1, () -> c.spotifyCoverBlur, v -> c.spotifyCoverBlur = v, ""), 1, 1);
		place(toggle("invfx.sp.canvas", () -> c.spotifyCanvas, v -> c.spotifyCanvas = v), 0, 2);
		spotifyLoginButton = place(Button.builder(loginLabel(), b -> {
			if (SpotifyAuth.loggedIn()) {
				SpotifyAuth.logout();
			} else {
				SpotifyAuth.login();
				SpotifyCanvas.resetRefusal();
			}
			b.setMessage(loginLabel());
		}).bounds(0, 0, colW, 20).build(), 1, 2);
		spotifyLoginButton.setTooltip(Tooltip.create(Component.translatable("invfx.sp.login.tooltip")));
		labels.add(new Label(Component.translatable("invfx.sp.hint"), left, rowY(3) + 4));
		spotifyStatusY = rowY(4) + 4;
		canvasStatusY = rowY(5) + 4;
	}

	private static Component loginLabel() {
		if (SpotifyAuth.loggingIn()) {
			return Component.translatable("invfx.sp.login.waiting");
		}
		return Component.translatable(SpotifyAuth.loggedIn() ? "invfx.sp.logout" : "invfx.sp.login");
	}

	// ================================================================== widget factories

	private static MutableComponent label(String key, Object value) {
		return Component.translatable(key).append(": ").append(value instanceof Component comp ? comp : Component.literal(String.valueOf(value)));
	}

	private <E extends Enum<E>> Button cycle(String key, E[] values, Supplier<E> get, Consumer<E> set) {
		Supplier<Component> text = () -> label(key, Component.translatable(key + "." + get.get().name().toLowerCase(Locale.ROOT)));
		return Button.builder(text.get(), b -> {
			E next = values[(get.get().ordinal() + 1) % values.length];
			set.accept(next);
			b.setMessage(text.get());
		}).bounds(0, 0, colW, 20).build();
	}

	private Button toggle(String key, BooleanSupplier get, Consumer<Boolean> set) {
		Supplier<Component> text = () -> label(key, Component.translatable(get.getAsBoolean() ? "options.on" : "options.off"));
		return Button.builder(text.get(), b -> {
			set.accept(!get.getAsBoolean());
			b.setMessage(text.get());
		}).bounds(0, 0, colW, 20).build();
	}

	private SliderWidget percent(String key, IntSupplier get, IntConsumer set) {
		return intSlider(key, 0, 100, 1, get, set, "%");
	}

	private SliderWidget intSlider(String key, int min, int max, int step, IntSupplier get, IntConsumer set, String suffix) {
		return new SliderWidget(0, 0, colW, 20, min, max, step, get::getAsInt, v -> set.accept((int) Math.round(v)),
				v -> label(key, Math.round(v) + suffix));
	}

	/** Hex color field ("#RRGGBB") with a swatch; occupies one column cell. */
	private void colorField(String key, IntSupplier get, IntConsumer set, int col, int row) {
		int x = colX(col), y = rowY(row);
		labels.add(new Label(Component.translatable(key), x, y - 1));
		EditBox box = new EditBox(this.font, x, y + 9, colW - 18, 12, Component.translatable(key));
		box.setMaxLength(9);
		box.setValue(String.format(Locale.ROOT, "#%06X", get.getAsInt() & 0xFFFFFF));
		box.setResponder(v -> {
			Integer parsed = parseHex(v);
			if (parsed != null) {
				set.accept(parsed);
				box.setTextColor(0xFFE0E0E0);
			} else {
				box.setTextColor(0xFFFF6060);
			}
		});
		addRenderableWidget(box);
		swatches.add(new Swatch(get, x + colW - 14, y + 9));
	}

	private static @Nullable Integer parseHex(String s) {
		s = s.trim();
		if (s.startsWith("#")) s = s.substring(1);
		if (s.startsWith("0x") || s.startsWith("0X")) s = s.substring(2);
		if (s.length() == 8) s = s.substring(2); // AARRGGBB -> RRGGBB
		if (s.length() == 3) s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
		if (s.length() != 6) return null;
		try {
			return Integer.parseInt(s, 16);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	// ================================================================== rendering

	@Override
	public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		super.extractBackground(g, mouseX, mouseY, delta);
		// live preview of the background behind the settings
		MediaManager.drawBackground(g, 0, 0, this.width, this.height, 1f);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		// readable panel behind the controls
		g.fill(panelX0, panelY0, panelX1, panelY1, 0xB0000000);
		Gfx.outline(g, panelX0, panelY0, panelX1 - panelX0, panelY1 - panelY0, 0x40FFFFFF);

		if (tab == Tab.EQUALIZER && previewY1 - previewY0 > 12) {
			AudioEngine.touch();
			g.fill(panelX0, previewY0, panelX1, previewY1, 0x90000000);
			InvFxConfig c = InvFxConfig.get();
			if (c.eqEnabled) {
				EqualizerRenderer.drawInRect(g, c.eqStyle, panelX0 + 4, previewY0 + 3,
						panelX1 - panelX0 - 8, previewY1 - previewY0 - 6, 1f, true);
			}
		}

		super.extractRenderState(g, mouseX, mouseY, delta);

		g.centeredText(this.font, this.title, this.width / 2, 8, 0xFFFFFFFF);
		for (Label l : labels) {
			g.text(this.font, l.text(), l.x(), l.y(), 0xFFB8C0D0, true);
		}
		for (Swatch s : swatches) {
			g.fill(s.x(), s.y(), s.x() + 12, s.y() + 12, 0xFFFFFFFF);
			g.fill(s.x() + 1, s.y() + 1, s.x() + 11, s.y() + 11, 0xFF000000 | (s.color().getAsInt() & 0xFFFFFF));
		}
		if (statusY >= 0) {
			g.text(this.font, MediaManager.status(), left, statusY, 0xFFE8D080, true);
		}
		if (spotifyStatusY >= 0) {
			SpotifyBridge.touch();
			SpotifyBridge.NowPlaying np = SpotifyBridge.now();
			String line;
			if (!SpotifyBridge.supported()) {
				line = Component.translatable("invfx.sp.status.unsupported").getString();
			} else if (!InvFxConfig.get().spotifyEnabled) {
				line = Component.translatable("invfx.sp.status.off").getString();
			} else if (np.hasTrack()) {
				line = Component.translatable(np.playing() ? "invfx.sp.status.playing" : "invfx.sp.status.paused",
						np.artist() + " — " + np.title()).getString();
			} else if (np.running()) {
				line = Component.translatable("invfx.sp.status.idle").getString();
			} else {
				String st = SpotifyBridge.status();
				line = Component.translatable("invfx.sp.status.not_running").getString()
						+ (st.isEmpty() || st.equals("ok") || st.startsWith("Spotify") ? "" : " (" + st + ")");
			}
			g.text(this.font, line, left, spotifyStatusY, 0xFFE8D080, true);
		}
		if (spotifyLoginButton != null) {
			spotifyLoginButton.setMessage(loginLabel());
		}
		if (canvasStatusY >= 0) {
			String auth = SpotifyAuth.status();
			String cs = SpotifyCanvas.status();
			String line = Component.translatable("invfx.sp.canvas.status").getString() + ": "
					+ (!SpotifyAuth.loggedIn() ? Component.translatable("invfx.sp.canvas.need_login").getString()
					: (cs.isEmpty() ? "…" : cs))
					+ (auth.isEmpty() || auth.equals("logged in") ? "" : "  [" + auth + "]");
			g.text(this.font, line, left, canvasStatusY, 0xFFB8C0D0, true);
		}
		if (audioStatusY >= 0) {
			String st = AudioEngine.status();
			g.text(this.font, st.isEmpty() ? Component.translatable("invfx.eq.status.idle").getString() : st,
					left, audioStatusY, 0xFFE8D080, true);
		}
	}

	// ================================================================== events

	@Override
	public void onFilesDrop(List<Path> paths) {
		if (paths.isEmpty()) {
			return;
		}
		InvFxConfig.get().backgroundSource = paths.getFirst().toString();
		applyMedia();
		if (tab == Tab.BACKGROUND) {
			rebuildWidgets();
		}
	}

	@Override
	public void onClose() {
		InvFxConfig.get().sanitize();
		InvFxConfig.save();
		if (!mediaKey().equals(appliedMediaKey)) {
			MediaManager.reload();
		}
		this.minecraft.gui.setScreen(this.parent);
	}
}
