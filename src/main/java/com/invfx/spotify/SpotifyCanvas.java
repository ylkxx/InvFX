package com.invfx.spotify;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.invfx.InvFxClient;
import com.invfx.config.InvFxConfig;
import com.invfx.media.DynamicImage;
import com.invfx.media.VideoDecoder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Spotify Canvas (the short looping video some tracks have). The official login gives the exact
 * track id (Web API "currently playing"); the Canvas itself comes from Spotify's web-player GraphQL
 * (there is no public Canvas API). The mp4 is cached on disk and played with InvFX's ffmpeg decoder.
 */
public final class SpotifyCanvas {
	private static final String PATHFINDER = "https://api-partner.spotify.com/pathfinder/v2/query";
	private static final String CANVAS_HASH = "575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f";
	private static final String CLIENT_TOKEN_URL = "https://clienttoken.spotify.com/v1/clienttoken";
	private static final String WEB_PLAYER_CLIENT_ID = "d8a5ed958d274c2e8ee717e6a4b0971d";
	private static final long POLL_MS = 3000;
	private static final long IDLE_MS = 20_000;

	private static final HttpClient HTTP = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NORMAL)
			.connectTimeout(Duration.ofSeconds(15)).build();
	private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
		Thread t = new Thread(r, "InvFX Spotify canvas");
		t.setDaemon(true);
		return t;
	});

	/** trackId -> cached mp4 path, or "" when the track has no canvas. */
	private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

	// --- worker state
	private static volatile String trackId = "";
	private static volatile String trackName = "";
	private static volatile String canvasFile = "";
	private static volatile String status = "";
	private static volatile boolean apiRefused;
	private static String clientToken;
	private static long clientTokenExpires;
	private static long lastPoll;
	private static boolean polling;

	// --- render state
	private static String playingFile = "";
	private static CompletableFuture<VideoDecoder> opening;
	private static String openingFile = "";
	private static VideoDecoder video;
	private static DynamicImage texture;
	private static byte[] buffer;
	private static long frameSeen = -1;
	private static boolean hasFrame;
	private static long lastTouch;

	private SpotifyCanvas() {
	}

	public static String status() {
		return status;
	}

	public static boolean enabled() {
		InvFxConfig c = InvFxConfig.get();
		return c.spotifyEnabled && c.spotifyCanvas && SpotifyBridge.supported();
	}

	// ------------------------------------------------------------------ polling (worker)

	/** Render thread: keep things fresh while the inventory is open. */
	public static void touch() {
		lastTouch = Util.getMillis();
		if (!enabled() || !SpotifyAuth.loggedIn()) {
			return;
		}
		long now = Util.getMillis();
		if (!polling && now - lastPoll > POLL_MS) {
			lastPoll = now;
			polling = true;
			WORKER.execute(() -> {
				try {
					poll();
				} catch (Exception e) {
					status = "error: " + e.getMessage();
					InvFxClient.LOGGER.debug("Canvas poll failed", e);
				} finally {
					polling = false;
				}
			});
		}
	}

	private static void poll() throws Exception {
		String token = SpotifyAuth.accessToken();
		if (token == null) {
			status = "not logged in";
			return;
		}
		HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.spotify.com/v1/me/player/currently-playing"))
				.timeout(Duration.ofSeconds(15))
				.header("Authorization", "Bearer " + token)
				.GET().build();
		HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
		if (r.statusCode() == 401) {
			SpotifyAuth.invalidate();
			status = "token expired, refreshing";
			return;
		}
		if (r.statusCode() == 204 || r.body().isBlank()) {
			trackId = "";
			canvasFile = "";
			status = "nothing playing";
			return;
		}
		if (r.statusCode() / 100 != 2) {
			status = "Web API HTTP " + r.statusCode();
			return;
		}
		JsonObject o = JsonParser.parseString(r.body()).getAsJsonObject();
		JsonElement item = o.get("item");
		if (item == null || item.isJsonNull() || !item.getAsJsonObject().has("id") || item.getAsJsonObject().get("id").isJsonNull()) {
			trackId = "";
			canvasFile = "";
			status = "not a track";
			return;
		}
		String id = item.getAsJsonObject().get("id").getAsString();
		trackName = item.getAsJsonObject().has("name") ? item.getAsJsonObject().get("name").getAsString() : "";
		if (id.equals(trackId) && CACHE.containsKey(id)) {
			return;
		}
		trackId = id;
		canvasFile = "";
		if (apiRefused) {
			status = "Canvas API refused the official token";
			return;
		}
		String cached = CACHE.get(id);
		if (cached == null) {
			cached = fetchCanvas(id, token);
			if (cached != null) {
				CACHE.put(id, cached);
			}
		}
		if (cached != null && !cached.isEmpty()) {
			canvasFile = cached;
			status = "canvas";
		} else if (cached != null) {
			status = "this track has no canvas";
		}
	}

	/** @return mp4 path, "" when the track has no canvas, null on a temporary error. */
	private static String fetchCanvas(String id, String token) throws Exception {
		Path dir = FabricLoader.getInstance().getConfigDir().resolve("invfx").resolve("spotify").resolve("canvas");
		Path file = dir.resolve(id + ".mp4");
		if (Files.isRegularFile(file) && Files.size(file) > 0) {
			return file.toString();
		}
		String ct = clientToken();
		JsonObject body = JsonParser.parseString("""
				{"operationName":"canvas","variables":{"trackUri":"spotify:track:%s"},
				 "extensions":{"persistedQuery":{"version":1,"sha256Hash":"%s"}}}
				""".formatted(id, CANVAS_HASH)).getAsJsonObject();
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(PATHFINDER))
				.timeout(Duration.ofSeconds(20))
				.header("Authorization", "Bearer " + token)
				.header("Content-Type", "application/json")
				.header("Accept", "application/json")
				.header("app-platform", "WebPlayer")
				.POST(HttpRequest.BodyPublishers.ofString(body.toString()));
		if (ct != null) {
			b.header("client-token", ct);
		}
		HttpResponse<String> r = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
		if (r.statusCode() == 401 || r.statusCode() == 403) {
			apiRefused = true;
			String snippet = r.body().length() > 200 ? r.body().substring(0, 200) : r.body();
			InvFxClient.LOGGER.warn("Spotify Canvas API refused the official login token: HTTP {} {}", r.statusCode(), snippet);
			status = "Canvas API refused the official token (HTTP " + r.statusCode() + ")";
			return null;
		}
		if (r.statusCode() == 429) {
			status = "rate limited, later";
			return null;
		}
		if (r.statusCode() / 100 != 2) {
			InvFxClient.LOGGER.warn("Spotify Canvas query failed: HTTP {} {}", r.statusCode(),
					r.body().length() > 200 ? r.body().substring(0, 200) : r.body());
			status = "Canvas query HTTP " + r.statusCode();
			return null;
		}
		String url = null;
		try {
			JsonObject data = JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonObject("data");
			JsonObject tu = data == null ? null : data.getAsJsonObject("trackUnion");
			JsonElement canvas = tu == null ? null : tu.get("canvas");
			if (canvas != null && canvas.isJsonObject() && canvas.getAsJsonObject().has("url")
					&& !canvas.getAsJsonObject().get("url").isJsonNull()) {
				url = canvas.getAsJsonObject().get("url").getAsString();
			}
		} catch (RuntimeException e) {
			InvFxClient.LOGGER.debug("Unexpected canvas response: {}", r.body());
		}
		if (url == null || !url.toLowerCase(Locale.ROOT).contains(".mp4")) {
			return "";
		}
		Files.createDirectories(dir);
		Path tmp = Files.createTempFile(dir, id, ".part");
		HttpResponse<Path> dl = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build(),
				HttpResponse.BodyHandlers.ofFile(tmp));
		if (dl.statusCode() / 100 != 2 || Files.size(tmp) == 0) {
			Files.deleteIfExists(tmp);
			return null;
		}
		Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
		InvFxClient.LOGGER.info("Spotify Canvas cached for {} ({} KB)", id, Files.size(file) / 1024);
		return file.toString();
	}

	private static String clientToken() {
		if (clientToken != null && System.currentTimeMillis() < clientTokenExpires) {
			return clientToken;
		}
		try {
			byte[] dev = new byte[16];
			new SecureRandom().nextBytes(dev);
			String body = """
					{"client_data":{"client_version":"1.2.42.432.g3121","client_id":"%s",
					 "js_sdk_data":{"device_brand":"unknown","device_model":"unknown","os":"windows","os_version":"NT 10.0",
					 "device_id":"%s","device_type":"computer"}}}
					""".formatted(WEB_PLAYER_CLIENT_ID, HexFormat.of().formatHex(dev));
			HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(CLIENT_TOKEN_URL))
					.timeout(Duration.ofSeconds(15))
					.header("Content-Type", "application/json")
					.header("Accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(),
					HttpResponse.BodyHandlers.ofString());
			if (r.statusCode() / 100 != 2) {
				InvFxClient.LOGGER.warn("Spotify client-token request failed: HTTP {}", r.statusCode());
				return null;
			}
			JsonObject g = JsonParser.parseString(r.body()).getAsJsonObject().getAsJsonObject("granted_token");
			clientToken = g.get("token").getAsString();
			long ttl = g.has("expires_after_seconds") ? g.get("expires_after_seconds").getAsLong() : 1200;
			clientTokenExpires = System.currentTimeMillis() + Math.max(60, ttl - 60) * 1000;
			return clientToken;
		} catch (Exception e) {
			InvFxClient.LOGGER.warn("Spotify client-token request failed: {}", e.toString());
			return null;
		}
	}

	/** Lets the login screen retry after a new login. */
	public static void resetRefusal() {
		apiRefused = false;
		CACHE.values().removeIf(String::isEmpty);
	}

	// ------------------------------------------------------------------ playback (render thread)

	/**
	 * Canvas texture to draw now, or null (no canvas / not ready). Only when the Web API track
	 * matches what the Spotify app reports, so a stale canvas never sticks to the next song.
	 */
	public static DynamicImage frame() {
		if (!enabled()) {
			stopVideo();
			return null;
		}
		String want = canvasFile;
		SpotifyBridge.NowPlaying np = SpotifyBridge.now();
		if (want.isEmpty() || !np.hasTrack() || !np.title().equalsIgnoreCase(trackName)) {
			stopVideo();
			return null;
		}
		if (!want.equals(playingFile) && !want.equals(openingFile)) {
			stopVideo();
			openingFile = want;
			String ffmpeg = InvFxConfig.get().ffmpegPath;
			int maxH = InvFxConfig.get().videoMaxHeight;
			opening = CompletableFuture.supplyAsync(() -> {
				try {
					VideoDecoder v = new VideoDecoder(want, ffmpeg, true, maxH);
					v.probe();
					return v;
				} catch (Exception e) {
					InvFxClient.LOGGER.warn("Canvas video failed: {}", e.toString());
					return null;
				}
			}, WORKER);
		}
		if (opening != null && opening.isDone()) {
			VideoDecoder v = opening.join();
			opening = null;
			if (v != null && openingFile.equals(canvasFile)) {
				video = v;
				playingFile = openingFile;
				texture = new DynamicImage(v.width(), v.height());
				buffer = new byte[v.width() * v.height() * 4];
				frameSeen = -1;
				hasFrame = false;
				v.start();
			} else if (v != null) {
				v.stop();
			}
			openingFile = "";
		}
		if (video == null) {
			return null;
		}
		if (!video.isRunning()) {
			video.start();
		}
		long n = video.frameCount();
		if (n != frameSeen && video.copyLatest(buffer)) {
			frameSeen = n;
			texture.setRgbaBytes(buffer);
			hasFrame = true;
		}
		return hasFrame ? texture : null;
	}

	/** Client tick: stop ffmpeg when nobody looks. */
	public static void tick() {
		if (video != null && Util.getMillis() - lastTouch > IDLE_MS) {
			video.stop();
		}
	}

	private static void stopVideo() {
		if (video != null) {
			video.stop();
			video = null;
		}
		if (texture != null) {
			texture.close();
			texture = null;
		}
		playingFile = "";
		hasFrame = false;
	}

	public static void shutdown() {
		stopVideo();
		WORKER.shutdownNow();
	}
}
