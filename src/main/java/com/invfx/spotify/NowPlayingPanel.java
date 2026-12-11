package com.invfx.spotify;

import com.invfx.config.InvFxConfig;
import com.invfx.media.DynamicImage;
import com.invfx.render.Gfx;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;

/**
 * "Now playing" strip under the equalizer: cover thumbnail, title, artist, progress and
 * ⏮ ⏯ ⏭ buttons. The panel is drawn in the background pass; the buttons are real widgets.
 */
public final class NowPlayingPanel {
	public static final int HEIGHT = 28;
	private static final int BTN = 14;

	/** The three buttons of one screen. */
	public record Buttons(Button prev, Button play, Button next) {
		public void place(int[] r, boolean visible) {
			int y = r[1] + (HEIGHT - 2 - BTN) / 2;
			int x = r[2] - 4 - 3 * BTN - 4;
			prev.setX(x);
			play.setX(x + BTN + 2);
			next.setX(x + 2 * (BTN + 2));
			prev.setY(y);
			play.setY(y);
			next.setY(y);
			prev.visible = visible;
			play.visible = visible;
			next.visible = visible;
			boolean playing = SpotifyBridge.now().playing();
			play.setMessage(Component.literal(playing ? "⏸" : "▶"));
		}
	}

	private NowPlayingPanel() {
	}

	public static boolean enabled() {
		InvFxConfig c = InvFxConfig.get();
		return c.spotifyEnabled && c.spotifyPanel && SpotifyBridge.supported();
	}

	public static Buttons createButtons() {
		Button prev = Button.builder(Component.literal("⏮"), b -> SpotifyBridge.previous()).bounds(0, 0, BTN, BTN).build();
		Button play = Button.builder(Component.literal("⏯"), b -> SpotifyBridge.togglePlay()).bounds(0, 0, BTN, BTN).build();
		Button next = Button.builder(Component.literal("⏭"), b -> SpotifyBridge.next()).bounds(0, 0, BTN, BTN).build();
		prev.setTooltip(Tooltip.create(Component.translatable("invfx.sp.prev")));
		play.setTooltip(Tooltip.create(Component.translatable("invfx.sp.play")));
		next.setTooltip(Tooltip.create(Component.translatable("invfx.sp.next")));
		prev.visible = play.visible = next.visible = false;
		return new Buttons(prev, play, next);
	}

	/** Where the panel goes: right under the equalizer (or the window), above the window if no room. */
	public static int[] rect(Screen screen, int[] win) {
		InvFxConfig c = InvFxConfig.get();
		int winW = win[2] - win[0];
		int w = Math.max(winW, 176);
		int x0 = win[0] + (winW - w) / 2;
		boolean eqBelow = c.eqEnabled && (c.eqPosition == InvFxConfig.EqPosition.BELOW
				|| (c.eqPosition == InvFxConfig.EqPosition.AROUND && c.eqStyle != InvFxConfig.EqStyle.RADIAL));
		boolean eqAbove = c.eqEnabled && (c.eqPosition == InvFxConfig.EqPosition.ABOVE
				|| (c.eqPosition == InvFxConfig.EqPosition.AROUND && c.eqStyle != InvFxConfig.EqStyle.RADIAL));
		int y0 = win[3] + 3 + (eqBelow ? c.eqHeight + 3 : 0);
		if (y0 + HEIGHT > screen.height - 2) {
			// not enough room below: put it above the window (and above an equalizer there)
			y0 = win[1] - 3 - HEIGHT - (eqAbove ? c.eqHeight + 3 : 0);
			if (y0 < 2) {
				y0 = Math.max(2, screen.height - HEIGHT - 2);
			}
		}
		return new int[]{x0, y0, x0 + w, y0 + HEIGHT};
	}

	/** Should the panel be shown right now (enabled and Spotify has a track)? */
	public static boolean visible() {
		return enabled() && SpotifyBridge.now().hasTrack();
	}

	/** Draws the panel background, cover, texts and progress. Render thread. */
	public static void draw(GuiGraphicsExtractor g, int[] r, float fade) {
		SpotifyBridge.NowPlaying np = SpotifyBridge.now();
		if (!np.hasTrack()) {
			return;
		}
		Font font = Minecraft.getInstance().font;
		int x0 = r[0], y0 = r[1], x1 = r[2], y1 = r[3];
		int accent = CoverArt.averageColor();
		int a = Gfx.alpha(0.72f * fade);

		g.fill(x0, y0, x1, y1, Gfx.argb(a, 0x0C0C10));
		Gfx.outline(g, x0, y0, x1 - x0, y1 - y0, Gfx.argb(Gfx.alpha(0.25f * fade), 0xFFFFFF));

		// cover thumbnail
		int cs = HEIGHT - 6;
		int cx = x0 + 3, cy = y0 + 2;
		DynamicImage cover = CoverArt.update() ? CoverArt.sharp() : null;
		if (cover != null) {
			g.pose().pushMatrix();
			g.pose().translate(cx, cy);
			g.pose().scale(cs / (float) cover.width(), cs / (float) cover.height());
			g.blit(RenderPipelines.GUI_TEXTURED, cover.id(), 0, 0, 0f, 0f, cover.width(), cover.height(),
					cover.width(), cover.height(), Gfx.argb(Gfx.alpha(fade), 0xFFFFFF));
			g.pose().popMatrix();
		} else {
			g.fill(cx, cy, cx + cs, cy + cs, Gfx.argb(a, 0x303038));
			g.centeredText(font, "♪", cx + cs / 2, cy + (cs - 8) / 2, Gfx.argb(Gfx.alpha(fade), 0x1DB954));
		}

		// texts
		int tx = cx + cs + 5;
		int textW = (x1 - 4 - 3 * BTN - 4 - 4) - tx;
		g.text(font, fit(font, np.title(), textW), tx, y0 + 4, Gfx.argb(Gfx.alpha(fade), 0xFFFFFF), true);
		String sub = np.artist();
		long pos = np.livePositionMs();
		String time = np.durationMs() > 0 ? fmt(pos) + " / " + fmt(np.durationMs()) : "";
		g.text(font, fit(font, sub, textW), tx, y0 + 14, Gfx.argb(Gfx.alpha(fade), 0xB0B4C0), true);

		// progress bar along the bottom
		if (np.durationMs() > 0) {
			int bx0 = x0 + 1, bx1 = x1 - 1, by = y1 - 3;
			int filled = (int) ((bx1 - bx0) * Math.min(1.0, pos / (double) np.durationMs()));
			g.fill(bx0, by, bx1, by + 2, Gfx.argb(Gfx.alpha(0.25f * fade), 0xFFFFFF));
			int barColor = Gfx.lerpRgb(accent, 0xFFFFFF, 0.35f);
			g.fill(bx0, by, bx0 + filled, by + 2, Gfx.argb(Gfx.alpha(fade), barColor));
			// time above the buttons' left edge, tiny
			int tw = font.width(time);
			if (tw < textW + 3 * BTN) {
				g.pose().pushMatrix();
				g.pose().translate(x1 - 4 - tw * 0.6f, y0 + 1.5f);
				g.pose().scale(0.6f, 0.6f);
				g.text(font, time, 0, 0, Gfx.argb(Gfx.alpha(0.8f * fade), 0xB0B4C0), false);
				g.pose().popMatrix();
			}
		}
	}

	private static String fit(Font font, String s, int maxW) {
		if (s == null || maxW <= 0) {
			return "";
		}
		if (font.width(s) <= maxW) {
			return s;
		}
		int end = s.length();
		while (end > 0 && font.width(s.substring(0, end) + "…") > maxW) {
			end--;
		}
		return s.substring(0, end) + "…";
	}

	private static String fmt(long ms) {
		long t = Math.max(0, ms / 1000);
		return (t / 60) + ":" + String.format("%02d", t % 60);
	}
}
