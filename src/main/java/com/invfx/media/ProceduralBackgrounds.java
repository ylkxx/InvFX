package com.invfx.media;

import com.invfx.config.InvFxConfig;
import com.invfx.render.Gfx;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Util;

/** Animated backgrounds drawn with plain fills — used when no file/URL is set. */
public final class ProceduralBackgrounds {
	private ProceduralBackgrounds() {
	}

	public static void draw(GuiGraphicsExtractor g, InvFxConfig.BuiltinBackground type,
							int x0, int y0, int x1, int y1, float alpha, int colorA, int colorB) {
		if (type == InvFxConfig.BuiltinBackground.NONE || alpha <= 0.003f) {
			return;
		}
		float t = (Util.getMillis() % 3_600_000L) / 1000f;
		g.enableScissor(x0, y0, x1, y1);
		switch (type) {
			case GRADIENT -> gradient(g, x0, y0, x1, y1, alpha, colorA, colorB, t);
			case PARTICLES -> particles(g, x0, y0, x1, y1, alpha, colorA, colorB, t);
			case AURORA -> aurora(g, x0, y0, x1, y1, alpha, colorA, colorB, t);
			default -> {
			}
		}
		g.disableScissor();
	}

	private static int darken(int rgb, float k) {
		return Gfx.lerpRgb(rgb, 0x000000, k);
	}

	/** Slowly flowing two-color gradient made of vertical strips. */
	private static void gradient(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, float alpha, int a, int b, float t) {
		int w = x1 - x0;
		int strips = Math.max(1, Math.min(96, w / 4));
		int al = Gfx.alpha(alpha);
		for (int i = 0; i < strips; i++) {
			int sx0 = x0 + w * i / strips;
			int sx1 = x0 + w * (i + 1) / strips;
			float u = i / (float) strips;
			float k1 = 0.5f + 0.5f * (float) Math.sin(2 * Math.PI * (u * 0.8 + t * 0.06));
			float k2 = 0.5f + 0.5f * (float) Math.sin(2 * Math.PI * (u * 0.6 - t * 0.045) + 1.7);
			int top = darken(Gfx.lerpRgb(a, b, k1), 0.15f);
			int bottom = darken(Gfx.lerpRgb(b, a, k2), 0.55f);
			g.fillGradient(sx0, y0, sx1, y1, Gfx.argb(al, top), Gfx.argb(al, bottom));
		}
	}

	private static float hash(int n) {
		n = (n << 13) ^ n;
		n = n * (n * n * 15731 + 789221) + 1376312589;
		return (n & 0x7fffffff) / (float) 0x7fffffff;
	}

	/** Dark gradient with drifting, twinkling dots. */
	private static void particles(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, float alpha, int a, int b, float t) {
		int al = Gfx.alpha(alpha);
		g.fillGradient(x0, y0, x1, y1, Gfx.argb(al, darken(a, 0.8f)), Gfx.argb(al, darken(b, 0.85f)));
		int w = x1 - x0, h = y1 - y0;
		int count = Math.max(20, Math.min(160, w * h / 1800));
		for (int i = 0; i < count; i++) {
			float sx = hash(i * 3 + 1), sy = hash(i * 3 + 2), sp = hash(i * 3 + 3);
			float speed = 4f + sp * 14f;
			float px = (sx * w + (float) Math.sin(t * 0.3 + i) * 6f) % w;
			float py = ((sy * h - t * speed) % h + h) % h;
			float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t * (1.5 + sp * 2) + i));
			int size = sp > 0.85f ? 2 : 1;
			int col = Gfx.lerpRgb(a, b, sx);
			col = Gfx.lerpRgb(col, 0xFFFFFF, 0.5f);
			int x = x0 + (int) px, y = y0 + (int) py;
			g.fill(x, y, x + size, y + size, Gfx.argb(Gfx.alpha(alpha * tw), col));
		}
	}

	/** Northern-lights style waving bands. */
	private static void aurora(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, float alpha, int a, int b, float t) {
		int al = Gfx.alpha(alpha);
		g.fillGradient(x0, y0, x1, y1, Gfx.argb(al, 0x050816), Gfx.argb(al, 0x0B1630));
		int w = x1 - x0, h = y1 - y0;
		int step = Math.max(2, w / 160);
		for (int band = 0; band < 3; band++) {
			int col = Gfx.lerpRgb(a, b, band / 2f);
			float baseY = h * (0.28f + band * 0.14f);
			float thick = h * (0.10f + band * 0.02f);
			for (int x = 0; x < w; x += step) {
				float u = x / (float) w;
				float wave = (float) (Math.sin(u * 6.0 + t * (0.35 + band * 0.12) + band * 2.1) * 0.6
						+ Math.sin(u * 13.0 - t * 0.5 + band) * 0.25);
				float yc = baseY + wave * h * 0.07f;
				float intensity = 0.55f + 0.45f * (float) Math.sin(u * 9.0 + t * 0.8 + band * 1.3);
				int top = Gfx.argb(0, col);
				int mid = Gfx.argb(Gfx.alpha(alpha * 0.55f * intensity), col);
				int yTop = y0 + (int) (yc - thick), yMid = y0 + (int) yc, yBot = y0 + (int) (yc + thick * 0.5f);
				int xx = x0 + x;
				g.fillGradient(xx, yTop, xx + step, yMid, top, mid);
				g.fillGradient(xx, yMid, xx + step, yBot, mid, top);
			}
		}
	}
}
