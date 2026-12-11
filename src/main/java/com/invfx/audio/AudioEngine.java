package com.invfx.audio;

import com.invfx.config.InvFxConfig;

/**
 * Starts audio capture only while an InvFX screen with the equalizer is visible,
 * and stops it a few seconds after the last frame that needed it.
 */
public final class AudioEngine {
	private static final long IDLE_STOP_MS = 5_000;

	private static final SpectrumAnalyzer ANALYZER = new SpectrumAnalyzer();
	private static AudioCapture capture;
	private static InvFxConfig.AudioSourceType activeType;
	private static String activeDevice;
	private static volatile long lastTouch;

	private AudioEngine() {
	}

	public static SpectrumAnalyzer analyzer() {
		return ANALYZER;
	}

	/** Called every frame the equalizer is drawn. */
	public static void touch() {
		lastTouch = System.currentTimeMillis();
		InvFxConfig cfg = InvFxConfig.get();
		if (!cfg.eqEnabled) {
			return;
		}
		boolean changed = capture != null
				&& (activeType != cfg.audioSource || !cfg.inputDevice.equals(activeDevice));
		if (changed) {
			stop();
		}
		if (capture == null) {
			activeType = cfg.audioSource;
			activeDevice = cfg.inputDevice;
			if (cfg.audioSource == InvFxConfig.AudioSourceType.SYSTEM_LOOPBACK && WasapiLoopbackCapture.isSupported()) {
				capture = new WasapiLoopbackCapture(ANALYZER, cfg.inputDevice);
			} else {
				capture = new JavaSoundCapture(ANALYZER, cfg.inputDevice);
			}
			capture.start();
		}
	}

	public static void tick() {
		if (capture != null && System.currentTimeMillis() - lastTouch > IDLE_STOP_MS) {
			stop();
		}
	}

	public static String status() {
		if (capture == null) {
			return "";
		}
		String s = capture.status();
		return s == null ? "" : s;
	}

	public static synchronized void stop() {
		if (capture != null) {
			capture.stop();
			capture = null;
		}
	}

	public static void shutdown() {
		stop();
	}
}
