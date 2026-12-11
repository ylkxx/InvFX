package com.invfx.render;

import com.invfx.audio.AudioEngine;
import com.invfx.config.InvFxConfig;
import com.invfx.media.MediaManager;
import com.invfx.mixin.AbstractContainerScreenAccessor;
import com.invfx.spotify.CoverArt;
import com.invfx.spotify.NowPlayingPanel;
import com.invfx.spotify.SpotifyBridge;
import com.invfx.media.DynamicImage;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.util.Util;
import net.minecraft.world.inventory.Slot;

import java.util.Map;
import java.util.WeakHashMap;

/** Everything InvFX draws on container screens. */
public final class InventoryRenderer {
	private static final Map<Screen, Long> OPEN_TIMES = new WeakHashMap<>();
	private static final long FADE_MS = 180;

	private InventoryRenderer() {
	}

	public static boolean applies(Screen screen) {
		InvFxConfig cfg = InvFxConfig.get();
		if (!cfg.enabled || !(screen instanceof AbstractContainerScreen<?>)) {
			return false;
		}
		if (screen instanceof CreativeModeInventoryScreen && !cfg.includeCreative) {
			return false;
		}
		if (cfg.applyTo == InvFxConfig.ApplyTo.INVENTORY_ONLY) {
			return screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen;
		}
		return true;
	}

	public static void onOpened(Screen screen) {
		OPEN_TIMES.putIfAbsent(screen, Util.getMillis());
	}

	private static float fade(Screen screen) {
		if (!InvFxConfig.get().fadeIn) {
			return 1f;
		}
		Long t0 = OPEN_TIMES.get(screen);
		if (t0 == null) {
			return 1f;
		}
		float f = (Util.getMillis() - t0) / (float) FADE_MS;
		f = Math.max(0f, Math.min(1f, f));
		return f * f * (3 - 2 * f); // smoothstep
	}

	/** Window rectangle of a container screen: {x0, y0, x1, y1}. */
	public static int[] windowRect(AbstractContainerScreen<?> screen) {
		AbstractContainerScreenAccessor acc = (AbstractContainerScreenAccessor) screen;
		int x0 = acc.invfx$getLeftPos(), y0 = acc.invfx$getTopPos();
		return new int[]{x0, y0, x0 + acc.invfx$getImageWidth(), y0 + acc.invfx$getImageHeight()};
	}

	/** Called at the end of Screen#extractBackground — i.e. after the world dim/blur, before the window texture. */
	public static void onBaseBackground(AbstractContainerScreen<?> screen, GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
		WindowGlass.deactivate();
		if (!applies(screen)) {
			return;
		}
		try {
			InvFxConfig cfg = InvFxConfig.get();
			float fade = fade(screen);
			int[] win = windowRect(screen);

			// 1. background media (image / gif / video / built-in)
			int bx0, by0, bx1, by1;
			if (cfg.backgroundArea == InvFxConfig.BackgroundArea.WINDOW) {
				bx0 = win[0];
				by0 = win[1];
				bx1 = win[2];
				by1 = win[3];
			} else {
				bx0 = 0;
				by0 = 0;
				bx1 = screen.width;
				by1 = screen.height;
			}
			if (cfg.spotifyEnabled) {
				SpotifyBridge.touch();
			}
			if (!drawSpotifyCover(g, cfg, bx0, by0, bx1, by1, fade)) {
				MediaManager.drawBackground(g, bx0, by0, bx1, by1, fade);
			}

			// 2. equalizer (behind the window; outside positions don't overlap it anyway)
			if (cfg.eqEnabled) {
				AudioEngine.touch();
				EqualizerRenderer.draw(g, screen.width, screen.height, win, fade);
			}

			// 2b. Spotify "now playing" panel (buttons are widgets added in InvFxClient)
			if (NowPlayingPanel.visible()) {
				NowPlayingPanel.draw(g, NowPlayingPanel.rect(screen, win), fade);
			}

			// 3. translucent / tinted vanilla window
			float windowAlpha = cfg.windowOpacity / 100f;
			windowAlpha = 1f - (1f - windowAlpha) * fade;
			int glass = Gfx.argb(Gfx.alpha(windowAlpha), cfg.windowTint);
			if (glass != 0xFFFFFFFF) {
				WindowGlass.activate(win[0], win[1], win[2], win[3], glass);
			}
		} catch (Throwable t) {
			RenderErrors.report("background", t);
		}
	}

	/** Album cover of the playing Spotify track as the background. Returns false to fall back to the normal one. */
	private static boolean drawSpotifyCover(net.minecraft.client.gui.GuiGraphicsExtractor g, InvFxConfig cfg,
										   int x0, int y0, int x1, int y1, float fade) {
		if (!cfg.spotifyEnabled || !cfg.spotifyCoverBackground || !SpotifyBridge.now().hasTrack()) {
			return false;
		}
		com.invfx.spotify.SpotifyCanvas.touch();
		DynamicImage canvas = com.invfx.spotify.SpotifyCanvas.frame();
		if (canvas != null) {
			int color = Gfx.argb(Gfx.alpha(cfg.backgroundOpacity / 100f * fade), 0xFFFFFF);
			Gfx.drawFitted(g, canvas.id(), canvas.width(), canvas.height(), x0, y0, x1, y1, InvFxConfig.Fit.COVER, color);
			if (cfg.backgroundDim > 0) {
				g.fill(x0, y0, x1, y1, Gfx.argb(Gfx.alpha(cfg.backgroundDim / 100f * fade), 0x000000));
			}
			return true;
		}
		if (!CoverArt.update()) {
			return false;
		}
		DynamicImage tex = CoverArt.blurred();
		if (tex == null) {
			return false;
		}
		int color = Gfx.argb(Gfx.alpha(cfg.backgroundOpacity / 100f * fade), 0xFFFFFF);
		Gfx.drawFitted(g, tex.id(), tex.width(), tex.height(), x0, y0, x1, y1, InvFxConfig.Fit.COVER, color);
		if (cfg.backgroundDim > 0) {
			g.fill(x0, y0, x1, y1, Gfx.argb(Gfx.alpha(cfg.backgroundDim / 100f * fade), 0x000000));
		}
		return true;
	}

	/** Fabric afterBackground event: the whole container background (texture, sprites, player model) is done. */
	public static void onAfterBackground(Screen screen, GuiGraphicsExtractor g) {
		WindowGlass.deactivate();
		if (!applies(screen) || !(screen instanceof AbstractContainerScreen<?> container)) {
			return;
		}
		try {
			InvFxConfig cfg = InvFxConfig.get();
			if (cfg.slotStyle == InvFxConfig.SlotStyle.VANILLA) {
				return;
			}
			float fade = fade(screen);
			int[] win = windowRect(container);
			int fillA = Gfx.alpha(cfg.slotFillOpacity / 100f * fade);
			int lineA = Gfx.alpha(0.55f * fade);
			int fill = Gfx.argb(fillA, 0x000000);
			int line = Gfx.argb(lineA, cfg.accentColor);
			int highlight = Gfx.argb(Gfx.alpha(0.12f * fade), 0xFFFFFF);
			for (Slot slot : container.getMenu().slots) {
				if (!slot.isActive()) {
					continue;
				}
				int x = win[0] + slot.x - 1;
				int y = win[1] + slot.y - 1;
				if (cfg.slotStyle == InvFxConfig.SlotStyle.GLASS) {
					g.fill(x + 1, y + 1, x + 17, y + 17, fill);
					g.fill(x + 1, y + 1, x + 17, y + 2, highlight);
				}
				Gfx.outline(g, x, y, 18, 18, line);
			}
		} catch (Throwable t) {
			RenderErrors.report("slots", t);
		}
	}
}
