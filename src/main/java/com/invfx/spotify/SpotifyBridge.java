package com.invfx.spotify;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.invfx.InvFxClient;
import com.invfx.config.InvFxConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.Util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/**
 * Talks to the Spotify desktop app through Windows' media controls (GSMTC), using a small
 * PowerShell helper (assets/invfx/spotify/spotify-helper.ps1). No Spotify account or Premium needed.
 * The helper runs only while container screens are being looked at (plus a grace period).
 */
public final class SpotifyBridge {
	/** What Spotify is doing right now. {@code coverPath} may be empty. */
	public record NowPlaying(boolean running, String title, String artist, String album, boolean playing,
							 long positionMs, long durationMs, long sampledAt, String coverPath, int coverId) {
		static final NowPlaying NONE = new NowPlaying(false, "", "", "", false, 0, 0, 0, "", -1);

		/** Position extrapolated to now while playing. */
		public long livePositionMs() {
			long p = positionMs;
			if (playing) {
				p += Math.max(0, Util.getMillis() - sampledAt);
			}
			return durationMs > 0 ? Math.min(p, durationMs) : p;
		}

		public boolean hasTrack() {
			return running && !title.isEmpty();
		}
	}

	private static final long IDLE_STOP_MS = 60_000;
	private static final long RESTART_BACKOFF_MS = 10_000;

	private static volatile NowPlaying current = NowPlaying.NONE;
	private static volatile String status = "";
	private static Process process;
	private static OutputStream stdin;
	private static long lastTouch;
	private static long lastStartAttempt;
	private static int generation;

	private SpotifyBridge() {
	}

	public static NowPlaying now() {
		return current;
	}

	public static String status() {
		return status;
	}

	public static boolean supported() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
	}

	/** Called while something Spotify-related is on screen; starts the helper if needed. Render thread. */
	public static void touch() {
		lastTouch = Util.getMillis();
		InvFxConfig cfg = InvFxConfig.get();
		if (!cfg.spotifyEnabled || !supported()) {
			return;
		}
		if (process == null || !process.isAlive()) {
			long now = Util.getMillis();
			if (now - lastStartAttempt > RESTART_BACKOFF_MS) {
				lastStartAttempt = now;
				start();
			}
		}
	}

	/** Client tick: stop the helper when nobody looked at an inventory for a while. */
	public static void tick() {
		if (process != null && (Util.getMillis() - lastTouch > IDLE_STOP_MS || !InvFxConfig.get().spotifyEnabled)) {
			stop();
		}
	}

	public static void togglePlay() {
		send("toggle");
		NowPlaying n = current;
		if (n.running()) {
			// optimistic: flip the icon right away
			current = new NowPlaying(true, n.title(), n.artist(), n.album(), !n.playing(), n.livePositionMs(),
					n.durationMs(), Util.getMillis(), n.coverPath(), n.coverId());
		}
	}

	public static void next() {
		send("next");
	}

	public static void previous() {
		send("prev");
	}

	private static synchronized void send(String cmd) {
		if (stdin == null) {
			touch();
			return;
		}
		try {
			stdin.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
			stdin.flush();
		} catch (IOException e) {
			InvFxClient.LOGGER.debug("Spotify helper stdin closed: {}", e.toString());
		}
	}

	// ------------------------------------------------------------------ process

	private static Path dir() {
		return FabricLoader.getInstance().getConfigDir().resolve("invfx").resolve("spotify");
	}

	private static synchronized void start() {
		stop();
		try {
			Path dir = dir();
			Files.createDirectories(dir);
			Path script = dir.resolve("spotify-helper.ps1");
			Path custom = dir.resolve("spotify-helper.custom.ps1");
			if (Files.isRegularFile(custom)) {
				script = custom; // hand-edited helper for debugging; delete it to use the bundled one
			} else {
				try (InputStream in = SpotifyBridge.class.getResourceAsStream("/assets/invfx/spotify/spotify-helper.ps1")) {
					if (in == null) {
						status = "helper script missing in the jar";
						return;
					}
					Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
				}
			}
			String root = System.getenv("SystemRoot");
			String ps = root != null
					? Path.of(root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe").toString()
					: "powershell.exe";
			ProcessBuilder pb = new ProcessBuilder(List.of(ps, "-NoLogo", "-NoProfile", "-NonInteractive",
					"-ExecutionPolicy", "Bypass", "-File", script.toString(), dir.toString()));
			pb.redirectErrorStream(false);
			Process p = pb.start();
			process = p;
			stdin = p.getOutputStream();
			int gen = ++generation;
			status = "starting";
			Thread out = new Thread(() -> readLoop(p, gen), "InvFX Spotify helper");
			out.setDaemon(true);
			out.start();
			Thread err = new Thread(() -> drainErrors(p), "InvFX Spotify helper stderr");
			err.setDaemon(true);
			err.start();
		} catch (IOException e) {
			status = "cannot start PowerShell: " + e.getMessage();
			InvFxClient.LOGGER.warn("Spotify helper failed to start", e);
		}
	}

	public static synchronized void stop() {
		generation++;
		if (stdin != null) {
			try {
				stdin.close(); // the helper exits on EOF
			} catch (IOException ignored) {
			}
			stdin = null;
		}
		if (process != null) {
			process.destroyForcibly();
			process = null;
		}
		current = NowPlaying.NONE;
	}

	public static void shutdown() {
		stop();
	}

	private static void readLoop(Process p, int gen) {
		try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
			String line;
			while ((line = r.readLine()) != null) {
				if (gen != generation) {
					return;
				}
				line = line.replace("\uFEFF", "").trim(); // PowerShell may start with a UTF-8 BOM
				if (!line.startsWith("{")) {
					continue;
				}
				try {
					JsonObject o = JsonParser.parseString(line).getAsJsonObject();
					if (o.has("error")) {
						status = str(o, "error");
						continue;
					}
					current = parse(o);
					status = current.running() ? "ok" : "Spotify is not running";
				} catch (RuntimeException e) {
					InvFxClient.LOGGER.debug("Bad helper line: {}", line);
				}
			}
		} catch (IOException ignored) {
			// process ended
		}
		if (gen == generation) {
			current = NowPlaying.NONE;
			status = "helper stopped";
		}
	}

	private static NowPlaying parse(JsonObject o) {
		boolean running = bool(o, "running");
		if (!running) {
			return NowPlaying.NONE;
		}
		long pos = lng(o, "pos");
		long at = lng(o, "at");
		long now = lng(o, "now");
		boolean playing = bool(o, "playing");
		// Windows reports the position at its own update time; move it to "now"
		if (playing && at > 0 && now > at) {
			pos += now - at;
		}
		return new NowPlaying(true, str(o, "title"), str(o, "artist"), str(o, "album"), playing,
				pos, lng(o, "dur"), Util.getMillis(), str(o, "cover"), (int) lng(o, "coverId"));
	}

	private static void drainErrors(Process p) {
		try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
			String line;
			int logged = 0;
			while ((line = r.readLine()) != null) {
				if (!line.isBlank() && logged++ < 20) {
					InvFxClient.LOGGER.warn("Spotify helper: {}", line);
				}
			}
		} catch (IOException ignored) {
		}
	}

	private static String str(JsonObject o, String k) {
		JsonElement e = o.get(k);
		return e == null || e.isJsonNull() ? "" : e.getAsString();
	}

	private static long lng(JsonObject o, String k) {
		JsonElement e = o.get(k);
		try {
			return e == null || e.isJsonNull() ? 0 : e.getAsLong();
		} catch (RuntimeException ex) {
			return 0;
		}
	}

	private static boolean bool(JsonObject o, String k) {
		JsonElement e = o.get(k);
		return e != null && !e.isJsonNull() && e.getAsBoolean();
	}
}
