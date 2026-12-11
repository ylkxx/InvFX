package com.invfx.render;

import com.invfx.audio.AudioEngine;
import com.invfx.audio.SpectrumAnalyzer;
import com.invfx.config.InvFxConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Util;

/** Draws the audio visualizer in one of four styles. Render thread only. */
public final class EqualizerRenderer {
	private static final int MAX_BARS = 128;
	private static final float[] TARGET = new float[MAX_BARS];
	private static final float[] VALUE = new float[MAX_BARS];
	private static final float[] PEAK = new float[MAX_BARS];
	private static final float[] WAVE = new float[1024];
	private static long lastTime = Util.getMillis();

	private EqualizerRenderer() {
	}

	/**
	 * @param win container window rect {x0,y0,x1,y1}; may be null (preview), then the rect from
	 *            {@link #drawInRect} is used.
	 */
	public static void draw(GuiGraphicsExtractor g, int screenW, int screenH, int[] win, float fade) {
		InvFxConfig cfg = InvFxConfig.get();
		int winW = win[2] - win[0], winH = win[3] - win[1];
		int h = cfg.eqHeight;
		switch (cfg.eqPosition) {
			case BELOW -> {
				int y = win[3] + 3;
				drawInRect(g, cfg.eqStyle, win[0], y, winW, Math.min(h, screenH - y), fade, false);
			}
			case ABOVE -> {
				int y = Math.max(0, win[1] - 3 - h);
				drawInRect(g, cfg.eqStyle, win[0], y, winW, win[1] - 3 - y, fade, true);
			}
			case SCREEN_BOTTOM -> drawInRect(g, cfg.eqStyle, 0, screenH - h, screenW, h, fade, true);
			case INSIDE_WINDOW -> drawInRect(g, cfg.eqStyle, win[0] + 4, win[1] + 4, winW - 8, winH - 8, fade, true);
			case AROUND -> {
				if (cfg.eqStyle == InvFxConfig.EqStyle.RADIAL) {
					update(cfg);
					float cx = (win[0] + win[2]) / 2f, cy = (win[1] + win[3]) / 2f;
					float r = (float) Math.sqrt(winW * winW + winH * winH) / 2f + 2f;
					radial(g, cfg, cx, cy, r, h, fade);
				} else {
					int yb = win[3] + 3;
					drawInRect(g, cfg.eqStyle, win[0], yb, winW, Math.min(h, screenH - yb), fade, false);
					int ya = Math.max(0, win[1] - 3 - h);
					drawInRect(g, cfg.eqStyle, win[0], ya, winW, win[1] - 3 - ya, fade, true);
				}
			}
		}
	}

	/** Draws the configured equalizer into an arbitrary rectangle (also used by the settings preview). */
	public static void drawInRect(GuiGraphicsExtractor g, InvFxConfig.EqStyle style, int x, int y, int w, int h, float fade, boolean growUp) {
		if (w <= 4 || h <= 2) {
			return;
		}
		InvFxConfig cfg = InvFxConfig.get();
		update(cfg);
		switch (style) {
			case BARS -> bars(g, cfg, x, y, w, h, fade, growUp, false);
			case MIRROR -> bars(g, cfg, x, y, w, h, fade, growUp, true);
			case WAVE -> wave(g, cfg, x, y, w, h, fade);
			case RADIAL -> {
				float r = Math.min(w, h) / 4f;
				radial(g, cfg, x + w / 2f, y + h / 2f, r, Math.min(w, h) / 2f - r - 1, fade);
			}
		}
	}

	// ---------------------------------------------------------------- analysis + smoothing

	private static long lastUpdate = -1;

	private static void update(InvFxConfig cfg) {
		long now = Util.getMillis();
		if (now == lastUpdate) {
			return; // already updated this frame
		}
		lastUpdate = now;
		float dt = Math.min(0.1f, (now - lastTime) / 1000f);
		lastTime = now;
		int n = cfg.eqBars;
		SpectrumAnalyzer an = AudioEngine.analyzer();
		an.bands(TARGET, n, cfg.eqMinFreq, cfg.eqMaxFreq, cfg.eqGain);
		float frames = dt * 60f;
		float attack = 1f - (float) Math.pow(0.3, frames);
		float decay = (float) Math.pow(cfg.eqSmoothing, frames);
		for (int i = 0; i < n; i++) {
			float t = TARGET[i];
			if (t > VALUE[i]) {
				VALUE[i] += (t - VALUE[i]) * attack;
			} else {
				VALUE[i] = VALUE[i] * decay + t * (1f - decay);
			}
			PEAK[i] = Math.max(VALUE[i], PEAK[i] - dt * 0.45f);
		}
	}

	private static int barColor(InvFxConfig cfg, int i, int n, float v) {
		return switch (cfg.eqColorMode) {
			case SOLID -> cfg.eqColor1;
			case GRADIENT -> Gfx.lerpRgb(cfg.eqColor1, cfg.eqColor2, v);
			case RAINBOW -> Gfx.hsv(i / (float) n * 0.85f + Util.getMillis() / 20000f, 0.75f, 1f);
		};
	}

	// ---------------------------------------------------------------- styles

	private static void bars(GuiGraphicsExtractor g, InvFxConfig cfg, int x, int y, int w, int h, float fade, boolean growUp, boolean mirror) {
		int n = cfg.eqBars;
		int gap = cfg.eqGap;
		while (n > 8 && (w - gap * (n - 1)) / n < 1) {
			n /= 2; // too narrow for this many bars
		}
		int alpha = Gfx.alpha(cfg.eqOpacity / 100f * fade);
		int peakAlpha = Gfx.alpha(cfg.eqOpacity / 100f * fade * 0.9f);
		int baseAlpha = Gfx.alpha(cfg.eqOpacity / 100f * fade * 0.25f);
		int bands = cfg.eqBars;
		for (int i = 0; i < n; i++) {
			int bx0 = x + w * i / n;
			int bx1 = x + w * (i + 1) / n - gap;
			if (bx1 <= bx0) bx1 = bx0 + 1;
			// when n was reduced, sample the matching band
			int bi = Math.min(bands - 1, i * bands / n);
			float v = VALUE[bi];
			float p = PEAK[bi];
			int c = barColor(cfg, i, n, v);
			int cBottom = cfg.eqColorMode == InvFxConfig.EqColorMode.GRADIENT ? cfg.eqColor1 : c;

			if (mirror) {
				int mid = y + h / 2;
				int len = Math.max(1, Math.round(v * h / 2f));
				g.fillGradient(bx0, mid - len, bx1, mid, Gfx.argb(alpha, c), Gfx.argb(alpha, cBottom));
				g.fillGradient(bx0, mid, bx1, mid + len, Gfx.argb(alpha, cBottom), Gfx.argb(alpha, c));
				if (cfg.eqPeaks) {
					int pl = Math.round(p * h / 2f);
					g.fill(bx0, mid - pl - 1, bx1, mid - pl, Gfx.argb(peakAlpha, cfg.eqColor2));
					g.fill(bx0, mid + pl, bx1, mid + pl + 1, Gfx.argb(peakAlpha, cfg.eqColor2));
				}
			} else {
				int len = Math.round(v * h);
				if (growUp) {
					// bars rise from the bottom edge (above the window, screen bottom, inside the window)
					int base = y + h;
					g.fill(bx0, base - 1, bx1, base, Gfx.argb(baseAlpha, c));
					if (len > 0) g.fillGradient(bx0, base - len, bx1, base, Gfx.argb(alpha, c), Gfx.argb(alpha, cBottom));
					if (cfg.eqPeaks) {
						int pl = Math.round(p * h);
						g.fill(bx0, base - pl - 1, bx1, base - pl, Gfx.argb(peakAlpha, cfg.eqColor2));
					}
				} else {
					// below the window: bars hang from the window edge downward
					g.fill(bx0, y, bx1, y + 1, Gfx.argb(baseAlpha, c));
					if (len > 0) g.fillGradient(bx0, y, bx1, y + len, Gfx.argb(alpha, cBottom), Gfx.argb(alpha, c));
					if (cfg.eqPeaks) {
						int pl = Math.round(p * h);
						g.fill(bx0, y + pl, bx1, y + pl + 1, Gfx.argb(peakAlpha, cfg.eqColor2));
					}
				}
			}
		}
	}

	private static void wave(GuiGraphicsExtractor g, InvFxConfig cfg, int x, int y, int w, int h, float fade) {
		int samples = Math.min(WAVE.length, 1024);
		AudioEngine.analyzer().latest(WAVE, samples);
		boolean silent = AudioEngine.analyzer().isSilent();
		int alpha = Gfx.alpha(cfg.eqOpacity / 100f * fade);
		float mid = y + h / 2f;
		int prevY = Math.round(mid);
		int thick = Math.max(1, cfg.eqGap);
		for (int px = 0; px < w; px++) {
			float s = silent ? 0f : WAVE[px * samples / w] * cfg.eqGain * 2.5f;
			s = Math.max(-1f, Math.min(1f, s));
			int yy = Math.round(mid - s * (h / 2f - 1));
			int c = switch (cfg.eqColorMode) {
				case SOLID -> cfg.eqColor1;
				case GRADIENT -> Gfx.lerpRgb(cfg.eqColor1, cfg.eqColor2, Math.abs(s));
				case RAINBOW -> Gfx.hsv(px / (float) w + Util.getMillis() / 20000f, 0.75f, 1f);
			};
			int top = Math.min(prevY, yy), bottom = Math.max(prevY, yy) + thick;
			g.fill(x + px, top, x + px + 1, bottom, Gfx.argb(alpha, c));
			if (cfg.eqPeaks) {
				// soft glow toward the center line
				g.fillGradient(x + px, Math.min(yy, Math.round(mid)), x + px + 1, Math.max(yy, Math.round(mid)) + 1,
						Gfx.argb(alpha / 4, c), Gfx.argb(alpha / 4, c));
			}
			prevY = yy;
		}
	}

	private static void radial(GuiGraphicsExtractor g, InvFxConfig cfg, float cx, float cy, float radius, float maxLen, float fade) {
		int n = cfg.eqBars;
		int alpha = Gfx.alpha(cfg.eqOpacity / 100f * fade);
		float circumference = (float) (2 * Math.PI * radius);
		int bw = Math.max(1, Math.round(circumference / n) - cfg.eqGap);
		float spin = cfg.eqColorMode == InvFxConfig.EqColorMode.RAINBOW ? Util.getMillis() / 8000f : 0f;
		for (int i = 0; i < n; i++) {
			// mirror the spectrum on both halves so the circle is symmetric
			int bi = i < n / 2 ? i : n - 1 - i;
			bi = Math.min(n - 1, bi * 2);
			float v = VALUE[bi];
			int len = Math.max(1, Math.round(v * maxLen));
			int c = barColor(cfg, bi, n, v);
			float angle = (float) (i * 2 * Math.PI / n - Math.PI / 2 + spin);
			g.pose().pushMatrix();
			g.pose().translate(cx, cy);
			g.pose().rotate(angle);
			int r = Math.round(radius);
			if (cfg.eqColorMode == InvFxConfig.EqColorMode.GRADIENT) {
				// fillGradient is vertical; in rotated space draw a sequence of short segments
				int segs = Math.max(1, Math.min(6, len / 3));
				for (int s = 0; s < segs; s++) {
					int a0 = r + len * s / segs, a1 = r + len * (s + 1) / segs;
					int sc = Gfx.lerpRgb(cfg.eqColor1, cfg.eqColor2, (s + 1) / (float) segs * v);
					g.fill(a0, -bw / 2, a1, -bw / 2 + bw, Gfx.argb(alpha, sc));
				}
			} else {
				g.fill(r, -bw / 2, r + len, -bw / 2 + bw, Gfx.argb(alpha, c));
			}
			if (cfg.eqPeaks) {
				int pl = Math.round(PEAK[bi] * maxLen);
				g.fill(r + pl, -bw / 2, r + pl + 1, -bw / 2 + bw, Gfx.argb(alpha, cfg.eqColor2));
			}
			g.pose().popMatrix();
		}
	}
}
