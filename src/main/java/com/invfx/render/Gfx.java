package com.invfx.render;

import com.invfx.config.InvFxConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/** Small drawing helpers on top of GuiGraphicsExtractor. */
public final class Gfx {
	private Gfx() {
	}

	public static int argb(int alpha, int rgb) {
		return (clamp255(alpha) << 24) | (rgb & 0xFFFFFF);
	}

	public static int alpha(float a) {
		return clamp255(Math.round(a * 255f));
	}

	public static int clamp255(int v) {
		return Math.max(0, Math.min(255, v));
	}

	/** Linear interpolation between two RGB colors. */
	public static int lerpRgb(int c1, int c2, float t) {
		t = Math.max(0f, Math.min(1f, t));
		int r = (int) (((c1 >> 16) & 0xFF) + (((c2 >> 16) & 0xFF) - ((c1 >> 16) & 0xFF)) * t);
		int g = (int) (((c1 >> 8) & 0xFF) + (((c2 >> 8) & 0xFF) - ((c1 >> 8) & 0xFF)) * t);
		int b = (int) ((c1 & 0xFF) + ((c2 & 0xFF) - (c1 & 0xFF)) * t);
		return (r << 16) | (g << 8) | b;
	}

	/** HSV (all 0..1) to RGB int. */
	public static int hsv(float h, float s, float v) {
		h = h - (float) Math.floor(h);
		int i = (int) (h * 6f);
		float f = h * 6f - i;
		float p = v * (1 - s), q = v * (1 - f * s), t = v * (1 - (1 - f) * s);
		float r, g, b;
		switch (i % 6) {
			case 0 -> { r = v; g = t; b = p; }
			case 1 -> { r = q; g = v; b = p; }
			case 2 -> { r = p; g = v; b = t; }
			case 3 -> { r = p; g = q; b = v; }
			case 4 -> { r = t; g = p; b = v; }
			default -> { r = v; g = p; b = q; }
		}
		return ((int) (r * 255) << 16) | ((int) (g * 255) << 8) | (int) (b * 255);
	}

	/**
	 * Draws a whole texture of texW x texH pixels into the area (x0,y0)-(x1,y1) with the given fit,
	 * clipped to the area.
	 */
	public static void drawFitted(GuiGraphicsExtractor g, Identifier tex, int texW, int texH,
								  int x0, int y0, int x1, int y1, InvFxConfig.Fit fit, int color) {
		int aw = x1 - x0, ah = y1 - y0;
		if (aw <= 0 || ah <= 0 || texW <= 0 || texH <= 0) {
			return;
		}
		float sx, sy;
		switch (fit) {
			case STRETCH -> {
				sx = aw / (float) texW;
				sy = ah / (float) texH;
			}
			case CONTAIN -> {
				float s = Math.min(aw / (float) texW, ah / (float) texH);
				sx = s;
				sy = s;
			}
			default -> {
				float s = Math.max(aw / (float) texW, ah / (float) texH);
				sx = s;
				sy = s;
			}
		}
		float dw = texW * sx, dh = texH * sy;
		float dx = x0 + (aw - dw) / 2f, dy = y0 + (ah - dh) / 2f;

		g.enableScissor(x0, y0, x1, y1);
		g.pose().pushMatrix();
		g.pose().translate(dx, dy);
		g.pose().scale(sx, sy);
		g.blit(RenderPipelines.GUI_TEXTURED, tex, 0, 0, 0.0F, 0.0F, texW, texH, texW, texH, color);
		g.pose().popMatrix();
		g.disableScissor();
	}

	/** 1px outline rectangle. */
	public static void outline(GuiGraphicsExtractor g, int x, int y, int w, int h, int argb) {
		g.fill(x, y, x + w, y + 1, argb);
		g.fill(x, y + h - 1, x + w, y + h, argb);
		g.fill(x, y + 1, x + 1, y + h - 1, argb);
		g.fill(x + w - 1, y + 1, x + w, y + h - 1, argb);
	}
}
