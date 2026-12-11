package com.invfx.spotify;

import com.invfx.InvFxClient;
import com.invfx.config.InvFxConfig;
import com.invfx.media.DynamicImage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The album cover of the current Spotify track as two textures: sharp (for the panel thumbnail)
 * and blurred (for the inventory background, so a 300px cover doesn't look pixelated full-screen).
 * Render thread, except decoding.
 */
public final class CoverArt {
	private record Decoded(int coverId, int blur, int w, int h, int[] sharp, int[] blurred, int average) {
	}

	private static final ExecutorService DECODER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "InvFX cover decoder");
		t.setDaemon(true);
		return t;
	});

	private static DynamicImage sharp;
	private static DynamicImage blurred;
	private static int shownId = -1;
	private static int shownBlur = -1;
	private static int requestedId = -1;
	private static int requestedBlur = -1;
	private static CompletableFuture<Decoded> pending;
	private static int average = 0x404040;

	private CoverArt() {
	}

	/** Keeps the textures in sync with the current track. Returns true when a cover is available. */
	public static boolean update() {
		SpotifyBridge.NowPlaying np = SpotifyBridge.now();
		int blur = InvFxConfig.get().spotifyCoverBlur;
		if (!np.hasTrack() || np.coverPath().isEmpty()) {
			return false;
		}
		if (pending != null && pending.isDone()) {
			Decoded d = pending.join();
			pending = null;
			if (d != null && d.coverId() == requestedId && d.blur() == requestedBlur) {
				apply(d);
			}
		}
		if (pending == null && (np.coverId() != shownId || blur != shownBlur)
				&& (np.coverId() != requestedId || blur != requestedBlur)) {
			requestedId = np.coverId();
			requestedBlur = blur;
			String path = np.coverPath();
			int id = np.coverId();
			pending = CompletableFuture.supplyAsync(() -> decode(path, id, blur), DECODER);
		}
		return sharp != null && shownId == np.coverId();
	}

	public static DynamicImage sharp() {
		return sharp;
	}

	public static DynamicImage blurred() {
		return blurred != null ? blurred : sharp;
	}

	/** Average color of the cover (RGB), for accents. */
	public static int averageColor() {
		return average;
	}

	private static void apply(Decoded d) {
		if (sharp == null || sharp.width() != d.w() || sharp.height() != d.h()) {
			if (sharp != null) sharp.close();
			if (blurred != null) blurred.close();
			sharp = new DynamicImage(d.w(), d.h());
			blurred = new DynamicImage(d.w(), d.h());
		}
		sharp.setArgb(d.sharp());
		blurred.setArgb(d.blurred());
		shownId = d.coverId();
		shownBlur = d.blur();
		average = d.average();
	}

	private static Decoded decode(String path, int id, int blur) {
		try {
			// the helper may still be writing the file
			BufferedImage img = null;
			for (int i = 0; i < 5 && img == null; i++) {
				try {
					img = ImageIO.read(new File(path));
				} catch (Exception e) {
					Thread.sleep(150);
				}
			}
			if (img == null) {
				return null;
			}
			int w = Math.min(img.getWidth(), 640);
			int h = Math.min(img.getHeight(), 640);
			int[] px = new int[w * h];
			for (int y = 0; y < h; y++) {
				for (int x = 0; x < w; x++) {
					px[y * w + x] = img.getRGB(x * img.getWidth() / w, y * img.getHeight() / h) | 0xFF000000;
				}
			}
			int[] soft = blur > 0 ? boxBlur(boxBlur(boxBlur(px, w, h, blur), w, h, blur), w, h, blur) : px.clone();
			return new Decoded(id, blur, w, h, px, soft, average(px));
		} catch (Exception e) {
			InvFxClient.LOGGER.debug("Cover decode failed: {}", e.toString());
			return null;
		}
	}

	private static int average(int[] px) {
		long r = 0, g = 0, b = 0;
		for (int c : px) {
			r += (c >> 16) & 0xFF;
			g += (c >> 8) & 0xFF;
			b += c & 0xFF;
		}
		int n = Math.max(1, px.length);
		return (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
	}

	/** Separable box blur (three passes ≈ gaussian). */
	private static int[] boxBlur(int[] src, int w, int h, int r) {
		int[] tmp = new int[src.length];
		int[] out = new int[src.length];
		pass(src, tmp, w, h, r, true);
		pass(tmp, out, w, h, r, false);
		return out;
	}

	private static void pass(int[] src, int[] dst, int w, int h, int r, boolean horizontal) {
		int lines = horizontal ? h : w;
		int len = horizontal ? w : h;
		int div = 2 * r + 1;
		for (int l = 0; l < lines; l++) {
			int sr = 0, sg = 0, sb = 0;
			for (int i = -r; i <= r; i++) {
				int c = src[idx(l, Math.max(0, Math.min(len - 1, i)), w, horizontal)];
				sr += (c >> 16) & 0xFF;
				sg += (c >> 8) & 0xFF;
				sb += c & 0xFF;
			}
			for (int i = 0; i < len; i++) {
				dst[idx(l, i, w, horizontal)] = 0xFF000000 | (sr / div) << 16 | (sg / div) << 8 | (sb / div);
				int cOut = src[idx(l, Math.max(0, i - r), w, horizontal)];
				int cIn = src[idx(l, Math.min(len - 1, i + r + 1), w, horizontal)];
				sr += ((cIn >> 16) & 0xFF) - ((cOut >> 16) & 0xFF);
				sg += ((cIn >> 8) & 0xFF) - ((cOut >> 8) & 0xFF);
				sb += (cIn & 0xFF) - (cOut & 0xFF);
			}
		}
	}

	private static int idx(int line, int i, int w, boolean horizontal) {
		return horizontal ? line * w + i : i * w + line;
	}
}
