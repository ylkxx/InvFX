package com.invfx.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.invfx.InvFxClient;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * All settings of the mod. Saved as config/invfx.json.
 * Public fields on purpose: Gson (de)serializes them directly and the settings screen edits them in place.
 */
public final class InvFxConfig {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static InvFxConfig instance = new InvFxConfig();

	// ---------------------------------------------------------------- general
	public boolean enabled = true;
	public ApplyTo applyTo = ApplyTo.ALL_CONTAINERS;
	public boolean includeCreative = true;
	public boolean showGearButton = true;
	public boolean fadeIn = true;

	// ---------------------------------------------------------------- background
	/** Local path or http(s) URL of a PNG/JPG/BMP/GIF image or a video. Empty = built-in background. */
	public String backgroundSource = "";
	public BuiltinBackground builtinBackground = BuiltinBackground.GRADIENT;
	public BackgroundArea backgroundArea = BackgroundArea.SCREEN;
	public Fit fit = Fit.COVER;
	public int backgroundOpacity = 100;   // 0..100
	public int backgroundDim = 25;        // 0..100, darkening over the media
	public float gifSpeed = 1.0f;         // 0.25..3
	public boolean videoLoop = true;
	public int videoMaxHeight = 540;      // decode resolution cap
	public String ffmpegPath = "ffmpeg";  // "ffmpeg" = take it from PATH
	public int builtinColorA = 0x6A3DE8;
	public int builtinColorB = 0x18C6C6;

	// ---------------------------------------------------------------- window
	public int windowOpacity = 55;        // 0..100, opacity of the vanilla container texture
	public int windowTint = 0xFFFFFF;     // RGB multiplier for the vanilla texture
	public SlotStyle slotStyle = SlotStyle.GLASS;
	public int accentColor = 0x9FE7FF;    // slot outline color
	public int slotFillOpacity = 35;      // 0..100

	// ---------------------------------------------------------------- equalizer
	public boolean eqEnabled = true;
	public EqStyle eqStyle = EqStyle.BARS;
	public EqPosition eqPosition = EqPosition.BELOW;
	public int eqBars = 48;               // 8..128
	public int eqHeight = 40;             // gui pixels
	public int eqGap = 1;                 // 0..4
	public EqColorMode eqColorMode = EqColorMode.GRADIENT;
	public int eqColor1 = 0x18C6C6;
	public int eqColor2 = 0xB45CFF;
	public int eqOpacity = 85;            // 0..100
	public boolean eqPeaks = true;
	public float eqGain = 1.0f;           // 0.2..4
	public float eqSmoothing = 0.6f;      // 0..0.95
	public int eqMinFreq = 40;
	public int eqMaxFreq = 16000;
	public AudioSourceType audioSource = AudioSourceType.SYSTEM_LOOPBACK;
	/** Part of the input device name for AudioSourceType.INPUT_DEVICE (e.g. "Stereo Mix", "CABLE Output"). */
	public String inputDevice = "";

	// ---------------------------------------------------------------- spotify
	/** Read the Spotify desktop app through Windows media controls. */
	public boolean spotifyEnabled = true;
	/** Use the album cover of the playing track as the inventory background. */
	public boolean spotifyCoverBackground = true;
	/** "Now playing" panel with buttons under the equalizer. */
	public boolean spotifyPanel = true;
	/** Blur radius of the cover background in cover pixels (0 = sharp). */
	public int spotifyCoverBlur = 6;
	/** Play the track's Canvas video (needs the Spotify login) instead of the cover when there is one. */
	public boolean spotifyCanvas = true;
	/** Spotify app Client ID for the login; empty = the one shared with Elovate. */
	public String spotifyClientId = "";

	// ================================================================ enums

	public enum ApplyTo { ALL_CONTAINERS, INVENTORY_ONLY }

	public enum BuiltinBackground { NONE, GRADIENT, PARTICLES, AURORA }

	public enum BackgroundArea { SCREEN, WINDOW }

	public enum Fit { COVER, CONTAIN, STRETCH }

	public enum SlotStyle { VANILLA, GLASS, OUTLINE }

	public enum EqStyle { BARS, MIRROR, WAVE, RADIAL }

	public enum EqPosition { BELOW, ABOVE, SCREEN_BOTTOM, INSIDE_WINDOW, AROUND }

	public enum EqColorMode { SOLID, GRADIENT, RAINBOW }

	public enum AudioSourceType { SYSTEM_LOOPBACK, INPUT_DEVICE }

	// ================================================================ io

	public static InvFxConfig get() {
		return instance;
	}

	private static Path path() {
		return FabricLoader.getInstance().getConfigDir().resolve("invfx.json");
	}

	public static void load() {
		Path p = path();
		if (Files.exists(p)) {
			try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
				InvFxConfig c = GSON.fromJson(r, InvFxConfig.class);
				if (c != null) {
					instance = c;
				}
			} catch (Exception e) {
				InvFxClient.LOGGER.error("Could not read {}, using defaults", p, e);
			}
		}
		instance.sanitize();
		save();
	}

	public static void save() {
		try {
			Files.createDirectories(path().getParent());
			try (Writer w = Files.newBufferedWriter(path(), StandardCharsets.UTF_8)) {
				GSON.toJson(instance, w);
			}
		} catch (IOException e) {
			InvFxClient.LOGGER.error("Could not save config", e);
		}
	}

	/** Fixes nulls (enums missing in an old/hand-edited file) and out-of-range numbers. */
	public void sanitize() {
		if (applyTo == null) applyTo = ApplyTo.ALL_CONTAINERS;
		if (backgroundSource == null) backgroundSource = "";
		if (builtinBackground == null) builtinBackground = BuiltinBackground.GRADIENT;
		if (backgroundArea == null) backgroundArea = BackgroundArea.SCREEN;
		if (fit == null) fit = Fit.COVER;
		if (ffmpegPath == null || ffmpegPath.isBlank()) ffmpegPath = "ffmpeg";
		if (slotStyle == null) slotStyle = SlotStyle.GLASS;
		if (eqStyle == null) eqStyle = EqStyle.BARS;
		if (eqPosition == null) eqPosition = EqPosition.BELOW;
		if (eqColorMode == null) eqColorMode = EqColorMode.GRADIENT;
		if (audioSource == null) audioSource = AudioSourceType.SYSTEM_LOOPBACK;
		if (inputDevice == null) inputDevice = "";
		if (spotifyClientId == null) spotifyClientId = "";

		backgroundOpacity = clamp(backgroundOpacity, 0, 100);
		backgroundDim = clamp(backgroundDim, 0, 100);
		gifSpeed = Math.max(0.25f, Math.min(3f, gifSpeed));
		videoMaxHeight = clamp(videoMaxHeight, 144, 1080);
		windowOpacity = clamp(windowOpacity, 0, 100);
		slotFillOpacity = clamp(slotFillOpacity, 0, 100);
		eqBars = clamp(eqBars, 8, 128);
		eqHeight = clamp(eqHeight, 8, 200);
		eqGap = clamp(eqGap, 0, 4);
		eqOpacity = clamp(eqOpacity, 0, 100);
		eqGain = Math.max(0.2f, Math.min(4f, eqGain));
		eqSmoothing = Math.max(0f, Math.min(0.95f, eqSmoothing));
		eqMinFreq = clamp(eqMinFreq, 20, 1000);
		eqMaxFreq = clamp(eqMaxFreq, 2000, 20000);
		spotifyCoverBlur = clamp(spotifyCoverBlur, 0, 20);
		windowTint &= 0xFFFFFF;
		accentColor &= 0xFFFFFF;
		eqColor1 &= 0xFFFFFF;
		eqColor2 &= 0xFFFFFF;
		builtinColorA &= 0xFFFFFF;
		builtinColorB &= 0xFFFFFF;
	}

	private static int clamp(int v, int lo, int hi) {
		return Math.max(lo, Math.min(hi, v));
	}
}
