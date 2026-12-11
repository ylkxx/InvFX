package com.invfx.media;

import com.invfx.InvFxClient;
import com.invfx.config.InvFxConfig;
import com.invfx.render.Gfx;
import com.invfx.render.RenderErrors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns the current background: resolves the configured source (file / URL), decodes it off-thread,
 * uploads frames on the render thread and draws it.
 */
public final class MediaManager {
	private static final Set<String> IMAGE_EXT = Set.of("png", "jpg", "jpeg", "bmp", "gif");
	private static final Set<String> VIDEO_EXT = Set.of("mp4", "webm", "mkv", "mov", "avi", "m4v", "wmv", "flv", "m3u8", "ts", "mpg", "mpeg", "ogv", "webp", "apng");
	private static final long VIDEO_IDLE_STOP_MS = 20_000;
	private static final long MAX_DOWNLOAD = 100L * 1024 * 1024;

	private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "InvFX media loader");
		t.setDaemon(true);
		return t;
	});

	private sealed interface Loaded permits LoadedFrames, LoadedVideo, LoadedError {
	}

	private record LoadedFrames(ImageDecoder.Frames frames) implements Loaded {
	}

	private record LoadedVideo(VideoDecoder video) implements Loaded {
	}

	private record LoadedError(Component message) implements Loaded {
	}

	// --- state (render thread, except `status`)
	private static volatile Component status = Component.translatable("invfx.status.builtin");
	private static int loadId;
	private static CompletableFuture<Loaded> pending;
	private static int pendingId;

	private static ImageDecoder.Frames frames;
	private static DynamicImage frameTexture;
	private static int frameIndex = -1;
	private static double frameClock;
	private static long lastFrameTime;

	private static VideoDecoder video;
	private static DynamicImage videoTexture;
	private static byte[] videoBuffer;
	private static long videoFrameSeen = -1;
	private static boolean videoHasFrame;

	private static long lastTouch;

	private MediaManager() {
	}

	public static Component status() {
		return status;
	}

	// ------------------------------------------------------------------ loading

	/** (Re)loads the source from the config. Render thread. */
	public static void reload() {
		closeActive();
		InvFxConfig cfg = InvFxConfig.get();
		String src = normalize(cfg.backgroundSource);
		int id = ++loadId;
		if (src.isEmpty()) {
			pending = null;
			status = Component.translatable("invfx.status.builtin");
			return;
		}
		status = Component.translatable("invfx.status.loading");
		String ffmpeg = cfg.ffmpegPath;
		boolean loop = cfg.videoLoop;
		int maxH = cfg.videoMaxHeight;
		pendingId = id;
		pending = CompletableFuture.supplyAsync(() -> {
			try {
				return resolve(src, ffmpeg, loop, maxH);
			} catch (Throwable t) {
				InvFxClient.LOGGER.warn("Could not load background '{}'", src, t);
				String msg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
				return new LoadedError(Component.translatable("invfx.status.error", msg));
			}
		}, LOADER);
	}

	/** Strips quotes that Windows "Copy as path" adds and handles file: URIs. */
	public static String normalize(String s) {
		if (s == null) return "";
		s = s.trim();
		if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
			s = s.substring(1, s.length() - 1).trim();
		}
		if (s.toLowerCase(Locale.ROOT).startsWith("file:")) {
			try {
				s = Path.of(URI.create(s)).toString();
			} catch (Exception ignored) {
			}
		}
		return s;
	}

	private static boolean isUrl(String s) {
		String l = s.toLowerCase(Locale.ROOT);
		return l.startsWith("http://") || l.startsWith("https://");
	}

	private static String extension(String pathOrUrl) {
		String p = pathOrUrl;
		if (isUrl(p)) {
			try {
				p = URI.create(p).getPath();
			} catch (Exception ignored) {
			}
		}
		if (p == null) return "";
		int slash = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'));
		int dot = p.lastIndexOf('.');
		return dot > slash ? p.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
	}

	private static Loaded resolve(String src, String ffmpeg, boolean loop, int maxH) throws Exception {
		String ext = extension(src);
		if (isUrl(src)) {
			boolean image = IMAGE_EXT.contains(ext);
			if (!image && !VIDEO_EXT.contains(ext)) {
				String type = contentType(src);
				image = type.startsWith("image/") && !type.contains("webp");
				if (type.equals("image/gif")) ext = "gif";
				else if (image && ext.isEmpty()) ext = type.substring("image/".length()).replace("jpeg", "jpg");
			}
			if (image) {
				return new LoadedFrames(ImageDecoder.decode(download(src, ext.isEmpty() ? "img" : ext).toFile()));
			}
			return openVideo(src, ffmpeg, loop, maxH);
		}

		Path path = Path.of(src);
		if (!Files.isRegularFile(path)) {
			return new LoadedError(Component.translatable("invfx.status.not_found"));
		}
		if (IMAGE_EXT.contains(ext)) {
			try {
				return new LoadedFrames(ImageDecoder.decode(path.toFile()));
			} catch (IOException e) {
				InvFxClient.LOGGER.info("ImageIO could not decode {}, trying ffmpeg", path);
			}
		}
		return openVideo(path.toString(), ffmpeg, loop, maxH);
	}

	private static Loaded openVideo(String input, String ffmpeg, boolean loop, int maxH) throws IOException {
		if (!VideoDecoder.ffmpegAvailable(ffmpeg)) {
			return new LoadedError(Component.translatable("invfx.status.no_ffmpeg"));
		}
		VideoDecoder v = new VideoDecoder(input, ffmpeg, loop, maxH);
		v.probe();
		return new LoadedVideo(v);
	}

	private static HttpClient http() {
		return HttpClient.newBuilder()
				.followRedirects(HttpClient.Redirect.NORMAL)
				.connectTimeout(Duration.ofSeconds(15))
				.build();
	}

	private static String contentType(String url) {
		try {
			HttpRequest req = HttpRequest.newBuilder(URI.create(url))
					.method("HEAD", HttpRequest.BodyPublishers.noBody())
					.header("User-Agent", "InvFX/1.0")
					.timeout(Duration.ofSeconds(15))
					.build();
			HttpResponse<Void> resp = http().send(req, HttpResponse.BodyHandlers.discarding());
			return resp.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
		} catch (Exception e) {
			return "";
		}
	}

	private static Path download(String url, String ext) throws Exception {
		Path dir = FabricLoader.getInstance().getConfigDir().resolve("invfx").resolve("cache");
		Files.createDirectories(dir);
		String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(url.getBytes(StandardCharsets.UTF_8)));
		Path file = dir.resolve(hash + "." + ext);
		if (Files.isRegularFile(file) && Files.size(file) > 0) {
			return file;
		}
		HttpRequest req = HttpRequest.newBuilder(URI.create(url))
				.header("User-Agent", "InvFX/1.0")
				.timeout(Duration.ofSeconds(60))
				.GET().build();
		Path tmp = Files.createTempFile(dir, hash, ".part");
		HttpResponse<Path> resp = http().send(req, HttpResponse.BodyHandlers.ofFile(tmp));
		if (resp.statusCode() / 100 != 2) {
			Files.deleteIfExists(tmp);
			throw new IOException("HTTP " + resp.statusCode());
		}
		if (Files.size(tmp) > MAX_DOWNLOAD) {
			Files.deleteIfExists(tmp);
			throw new IOException("file is larger than 100 MB");
		}
		Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
		return file;
	}

	// ------------------------------------------------------------------ lifecycle

	private static void closeActive() {
		if (frameTexture != null) {
			frameTexture.close();
			frameTexture = null;
		}
		frames = null;
		frameIndex = -1;
		if (video != null) {
			video.stop();
			video = null;
		}
		if (videoTexture != null) {
			videoTexture.close();
			videoTexture = null;
		}
		videoBuffer = null;
		videoFrameSeen = -1;
		videoHasFrame = false;
	}

	private static void pollPending() {
		if (pending == null || !pending.isDone()) {
			return;
		}
		Loaded loaded = pending.join();
		boolean current = pendingId == loadId;
		pending = null;
		if (!current) {
			if (loaded instanceof LoadedVideo lv) lv.video().stop();
			return;
		}
		switch (loaded) {
			case LoadedFrames lf -> {
				ImageDecoder.Frames f = lf.frames();
				frames = f;
				frameTexture = new DynamicImage(f.width(), f.height());
				frameIndex = -1;
				frameClock = 0;
				lastFrameTime = Util.getMillis();
				status = f.animated()
						? Component.translatable("invfx.status.gif", f.width(), f.height(), f.argb().length)
						: Component.translatable("invfx.status.image", f.width(), f.height());
			}
			case LoadedVideo lv -> {
				video = lv.video();
				videoTexture = new DynamicImage(video.width(), video.height());
				videoBuffer = new byte[video.width() * video.height() * 4];
				video.start();
				status = Component.translatable("invfx.status.video", video.width(), video.height());
			}
			case LoadedError le -> status = le.message();
		}
	}

	/** Client tick: stop the ffmpeg process when nobody looks at the background. */
	public static void tick() {
		if (video != null && video.isRunning() && Util.getMillis() - lastTouch > VIDEO_IDLE_STOP_MS) {
			video.stop();
		}
	}

	public static void shutdown() {
		if (video != null) {
			video.stop();
		}
		LOADER.shutdownNow();
	}

	// ------------------------------------------------------------------ drawing

	/** Draws the background into the given area. Render thread. */
	public static void drawBackground(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, float fade) {
		lastTouch = Util.getMillis();
		InvFxConfig cfg = InvFxConfig.get();
		try {
			pollPending();
			int color = Gfx.argb(Gfx.alpha(cfg.backgroundOpacity / 100f * fade), 0xFFFFFF);
			boolean drawn = false;

			if (frames != null && frameTexture != null) {
				advanceFrames(cfg);
				Gfx.drawFitted(g, frameTexture.id(), frameTexture.width(), frameTexture.height(), x0, y0, x1, y1, cfg.fit, color);
				drawn = true;
			} else if (video != null && videoTexture != null) {
				if (!video.isRunning()) {
					video.start(); // resumed after idle stop
				}
				long n = video.frameCount();
				if (n != videoFrameSeen && video.copyLatest(videoBuffer)) {
					videoFrameSeen = n;
					videoTexture.setRgbaBytes(videoBuffer);
					videoHasFrame = true;
				}
				if (videoHasFrame) {
					Gfx.drawFitted(g, videoTexture.id(), videoTexture.width(), videoTexture.height(), x0, y0, x1, y1, cfg.fit, color);
					drawn = true;
				}
				String err = video.error();
				if (err != null && !videoHasFrame) {
					status = Component.translatable("invfx.status.error", err);
				}
			}

			if (!drawn) {
				ProceduralBackgrounds.draw(g, cfg.builtinBackground, x0, y0, x1, y1,
						cfg.backgroundOpacity / 100f * fade, cfg.builtinColorA, cfg.builtinColorB);
			}

			if (cfg.backgroundDim > 0) {
				g.fill(x0, y0, x1, y1, Gfx.argb(Gfx.alpha(cfg.backgroundDim / 100f * fade), 0x000000));
			}
		} catch (Throwable t) {
			RenderErrors.report("media", t);
		}
	}

	private static void advanceFrames(InvFxConfig cfg) {
		long now = Util.getMillis();
		int count = frames.argb().length;
		if (count == 1) {
			if (frameIndex != 0) {
				frameTexture.setArgb(frames.argb()[0]);
				frameIndex = 0;
			}
			return;
		}
		double dt = Math.min(1000, now - lastFrameTime) * cfg.gifSpeed;
		lastFrameTime = now;
		int idx = Math.max(frameIndex, 0);
		frameClock += dt;
		int guard = 0;
		while (frameClock >= frames.delaysMs()[idx] && guard++ < count) {
			frameClock -= frames.delaysMs()[idx];
			idx = (idx + 1) % count;
		}
		if (idx != frameIndex) {
			frameTexture.setArgb(frames.argb()[idx]);
			frameIndex = idx;
		}
	}

	/** Used by the settings screen to show whether a file is a supported type. */
	public static boolean looksSupported(File f) {
		String e = extension(f.getName());
		return IMAGE_EXT.contains(e) || VIDEO_EXT.contains(e);
	}
}
