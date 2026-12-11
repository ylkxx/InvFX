package com.invfx.render;

/**
 * Render-thread-only state: while active, vanilla blits that lie inside the container window
 * rectangle are drawn with {@link #color()} (alpha = window opacity, rgb = tint).
 */
public final class WindowGlass {
	private static boolean active;
	private static int left, top, right, bottom;
	private static int color = 0xFFFFFFFF;

	private WindowGlass() {
	}

	public static void activate(int x0, int y0, int x1, int y1, int argb) {
		active = true;
		left = x0;
		top = y0;
		right = x1;
		bottom = y1;
		color = argb;
	}

	public static void deactivate() {
		active = false;
	}

	/** True when a blit of the given rectangle belongs to the container window (with a small tolerance). */
	public static boolean covers(int x, int y, int w, int h) {
		if (!active) {
			return false;
		}
		final int tol = 4;
		return x >= left - tol && y >= top - tol && x + w <= right + tol && y + h <= bottom + tol
				&& w >= 24 && h >= 24; // small blits are icons/widgets, keep them opaque
	}

	public static int color() {
		return color;
	}
}
