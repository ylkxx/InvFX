package com.invfx.spotify;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.invfx.InvFxClient;
import com.invfx.config.InvFxConfig;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Official Spotify login (Authorization Code + PKCE, no client secret). Uses the same Spotify app
 * and redirect URI as Elovate: http://127.0.0.1:43821/elovate — the mod listens there during login.
 * Tokens are stored in config/invfx/spotify/auth.json.
 */
public final class SpotifyAuth {
	public static final String DEFAULT_CLIENT_ID = "47738dd37fd04207802cf96311422108";
	private static final int PORT = 43821;
	private static final String REDIRECT = "http://127.0.0.1:" + PORT + "/elovate";
	private static final String SCOPES = "user-read-currently-playing user-read-playback-state";

	private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

	private static String accessToken;
	private static String refreshToken;
	private static long expiresAt;
	private static String clientId;
	private static boolean loaded;
	private static volatile String status = "";
	private static volatile boolean loggingIn;

	private SpotifyAuth() {
	}

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("invfx").resolve("spotify").resolve("auth.json");
	}

	public static String status() {
		return status;
	}

	public static boolean loggingIn() {
		return loggingIn;
	}

	public static synchronized boolean loggedIn() {
		load();
		return refreshToken != null && !refreshToken.isEmpty();
	}

	private static String configuredClientId() {
		String id = InvFxConfig.get().spotifyClientId;
		return id == null || id.isBlank() ? DEFAULT_CLIENT_ID : id.trim();
	}

	// ------------------------------------------------------------------ login

	/** Opens the Spotify consent page in the browser and waits (in the background) for the redirect. */
	public static void login() {
		if (loggingIn) {
			return;
		}
		loggingIn = true;
		status = "waiting for the browser";
		Thread t = new Thread(SpotifyAuth::runLogin, "InvFX Spotify login");
		t.setDaemon(true);
		t.start();
	}

	private static void runLogin() {
		String cid = configuredClientId();
		try (ServerSocket server = new ServerSocket(PORT, 4, InetAddress.getLoopbackAddress())) {
			server.setSoTimeout(5 * 60 * 1000);
			byte[] rnd = new byte[64];
			new SecureRandom().nextBytes(rnd);
			String verifier = b64url(rnd);
			String challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
			byte[] st = new byte[16];
			new SecureRandom().nextBytes(st);
			String state = b64url(st);
			Map<String, String> q = new LinkedHashMap<>();
			q.put("client_id", cid);
			q.put("response_type", "code");
			q.put("redirect_uri", REDIRECT);
			q.put("code_challenge_method", "S256");
			q.put("code_challenge", challenge);
			q.put("scope", SCOPES);
			q.put("state", state);
			String url = "https://accounts.spotify.com/authorize?" + form(q);
			openBrowser(url);

			while (true) {
				try (Socket s = server.accept()) {
					s.setSoTimeout(5000);
					String line = readLine(s.getInputStream());
					if (line == null || !line.startsWith("GET ")) {
						continue;
					}
					String target = line.split(" ")[1];
					if (!target.startsWith("/elovate")) {
						respond(s.getOutputStream(), 404, "Not found");
						continue;
					}
					Map<String, String> params = query(target);
					if (params.containsKey("error")) {
						respond(s.getOutputStream(), 200, page("Вход отменён", "Можно закрыть вкладку и вернуться в игру."));
						status = "login cancelled: " + params.get("error");
						return;
					}
					if (!state.equals(params.get("state")) || !params.containsKey("code")) {
						respond(s.getOutputStream(), 400, "Bad request");
						continue;
					}
					JsonObject tok = tokenRequest(Map.of(
							"grant_type", "authorization_code",
							"code", params.get("code"),
							"redirect_uri", REDIRECT,
							"client_id", cid,
							"code_verifier", verifier));
					store(tok, cid);
					respond(s.getOutputStream(), 200, page("InvFX подключён к Spotify", "Можно закрыть вкладку и вернуться в игру."));
					status = "logged in";
					return;
				}
			}
		} catch (java.net.SocketTimeoutException e) {
			status = "login timed out";
		} catch (java.net.BindException e) {
			status = "port 43821 is busy (is Elovate logging in right now?)";
		} catch (Exception e) {
			status = "login failed: " + e.getMessage();
			InvFxClient.LOGGER.warn("Spotify login failed", e);
		} finally {
			loggingIn = false;
		}
	}

	public static synchronized void logout() {
		accessToken = null;
		refreshToken = null;
		expiresAt = 0;
		try {
			Files.deleteIfExists(file());
		} catch (IOException ignored) {
		}
		status = "logged out";
	}

	// ------------------------------------------------------------------ tokens

	/** A valid access token, refreshing it when needed; null when not logged in. Blocking — not on the render thread. */
	public static synchronized String accessToken() {
		load();
		if (refreshToken == null) {
			return null;
		}
		if (accessToken != null && System.currentTimeMillis() < expiresAt) {
			return accessToken;
		}
		try {
			JsonObject tok = tokenRequest(Map.of(
					"grant_type", "refresh_token",
					"refresh_token", refreshToken,
					"client_id", clientId != null ? clientId : configuredClientId()));
			store(tok, clientId != null ? clientId : configuredClientId());
			return accessToken;
		} catch (Exception e) {
			status = "token refresh failed: " + e.getMessage();
			if (String.valueOf(e.getMessage()).contains("invalid_grant")) {
				logout(); // revoked: ask for a new login
			}
			return null;
		}
	}

	/** Forces a refresh on the next call (after a 401). */
	public static synchronized void invalidate() {
		expiresAt = 0;
	}

	private static JsonObject tokenRequest(Map<String, String> body) throws IOException, InterruptedException {
		HttpRequest req = HttpRequest.newBuilder(URI.create("https://accounts.spotify.com/api/token"))
				.timeout(Duration.ofSeconds(20))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form(body)))
				.build();
		HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
		JsonObject j;
		try {
			j = JsonParser.parseString(r.body()).getAsJsonObject();
		} catch (RuntimeException e) {
			throw new IOException("HTTP " + r.statusCode());
		}
		if (r.statusCode() / 100 != 2) {
			String err = j.has("error") ? j.get("error").getAsString() : "HTTP " + r.statusCode();
			String desc = j.has("error_description") ? j.get("error_description").getAsString() : "";
			throw new IOException(err + (desc.isEmpty() ? "" : " (" + desc + ")"));
		}
		return j;
	}

	private static synchronized void store(JsonObject tok, String cid) throws IOException {
		accessToken = tok.get("access_token").getAsString();
		if (tok.has("refresh_token")) {
			refreshToken = tok.get("refresh_token").getAsString();
		}
		long expiresIn = tok.has("expires_in") ? tok.get("expires_in").getAsLong() : 3600;
		expiresAt = System.currentTimeMillis() + (expiresIn - 60) * 1000;
		clientId = cid;
		JsonObject o = new JsonObject();
		o.addProperty("refresh_token", refreshToken);
		o.addProperty("client_id", cid);
		Path f = file();
		Files.createDirectories(f.getParent());
		Path tmp = f.resolveSibling("auth.json.tmp");
		Files.writeString(tmp, o.toString(), StandardCharsets.UTF_8);
		Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	private static synchronized void load() {
		if (loaded) {
			return;
		}
		loaded = true;
		try {
			if (Files.exists(file())) {
				JsonObject o = JsonParser.parseString(Files.readString(file(), StandardCharsets.UTF_8)).getAsJsonObject();
				refreshToken = o.has("refresh_token") ? o.get("refresh_token").getAsString() : null;
				clientId = o.has("client_id") ? o.get("client_id").getAsString() : null;
			}
		} catch (Exception e) {
			InvFxClient.LOGGER.warn("Could not read Spotify login: {}", e.toString());
		}
	}

	// ------------------------------------------------------------------ helpers

	/** Opens the default browser (the game runs headless AWT, so no java.awt.Desktop). */
	private static void openBrowser(String url) throws IOException {
		String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
		ProcessBuilder pb;
		if (os.contains("win")) {
			pb = new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url);
		} else if (os.contains("mac")) {
			pb = new ProcessBuilder("open", url);
		} else {
			pb = new ProcessBuilder("xdg-open", url);
		}
		pb.start();
	}

	private static String b64url(byte[] b) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
	}

	private static String form(Map<String, String> m) {
		return m.entrySet().stream()
				.map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
				.collect(Collectors.joining("&"));
	}

	private static Map<String, String> query(String target) {
		Map<String, String> m = new LinkedHashMap<>();
		int q = target.indexOf('?');
		if (q < 0) {
			return m;
		}
		for (String part : target.substring(q + 1).split("&")) {
			int eq = part.indexOf('=');
			if (eq > 0) {
				m.put(URLDecoder.decode(part.substring(0, eq), StandardCharsets.UTF_8),
						URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8));
			}
		}
		return m;
	}

	private static String readLine(InputStream in) throws IOException {
		StringBuilder b = new StringBuilder();
		int c;
		while ((c = in.read()) != -1 && c != '\n') {
			if (c != '\r') {
				b.append((char) c);
			}
			if (b.length() > 8192) {
				break;
			}
		}
		return c == -1 && b.length() == 0 ? null : b.toString();
	}

	private static void respond(OutputStream out, int code, String html) throws IOException {
		byte[] body = html.getBytes(StandardCharsets.UTF_8);
		String head = "HTTP/1.1 " + code + " OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + body.length
				+ "\r\nConnection: close\r\n\r\n";
		out.write(head.getBytes(StandardCharsets.ISO_8859_1));
		out.write(body);
		out.flush();
	}

	private static String page(String title, String text) {
		return "<!doctype html><meta charset=utf-8><title>InvFX</title>"
				+ "<body style=\"background:#121212;color:#fff;font-family:sans-serif;display:grid;place-items:center;height:100vh;margin:0\">"
				+ "<div style=\"text-align:center\"><h2 style=\"color:#1DB954\">" + title + "</h2><p>" + text + "</p></div>";
	}
}
