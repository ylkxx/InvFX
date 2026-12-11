package com.invfx.audio;

import com.invfx.InvFxClient;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Captures from an input device by (part of) its name — e.g. "Stereo Mix", "CABLE Output" (VB-Cable),
 * or "Monitor of ..." on Linux PulseAudio/PipeWire. Used on macOS/Linux or when chosen explicitly.
 */
public final class JavaSoundCapture implements AudioCapture {
	private final SampleSink sink;
	private final String deviceName;
	private volatile boolean running;
	private volatile String status = "";
	private Thread thread;

	public JavaSoundCapture(SampleSink sink, String deviceName) {
		this.sink = sink;
		this.deviceName = deviceName == null ? "" : deviceName.trim();
	}

	/** Names of all devices that can record. */
	public static List<String> inputDevices() {
		List<String> names = new ArrayList<>();
		DataLine.Info info = new DataLine.Info(TargetDataLine.class, null);
		for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
			try {
				if (AudioSystem.getMixer(mi).isLineSupported(info)) {
					names.add(mi.getName());
				}
			} catch (Exception ignored) {
			}
		}
		return names;
	}

	@Override
	public synchronized void start() {
		if (running) return;
		running = true;
		thread = new Thread(this::run, "InvFX JavaSound capture");
		thread.setDaemon(true);
		thread.start();
	}

	@Override
	public synchronized void stop() {
		running = false;
		if (thread != null) thread.interrupt();
	}

	@Override
	public String status() {
		return status;
	}

	private TargetDataLine open(AudioFormat format) throws Exception {
		DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);
		String wanted = deviceName.toLowerCase(Locale.ROOT);
		if (!wanted.isEmpty()) {
			for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
				if (mi.getName().toLowerCase(Locale.ROOT).contains(wanted)) {
					Mixer m = AudioSystem.getMixer(mi);
					if (m.isLineSupported(info)) {
						status = "Input: " + mi.getName();
						return (TargetDataLine) m.getLine(info);
					}
				}
			}
			throw new IllegalStateException("device '" + deviceName + "' not found");
		}
		status = "Input: default device";
		return (TargetDataLine) AudioSystem.getLine(info);
	}

	private void run() {
		while (running) {
			TargetDataLine line = null;
			try {
				AudioFormat format = new AudioFormat(44100f, 16, 2, true, false);
				line = open(format);
				line.open(format, 44100 / 10 * 4);
				line.start();
				sink.setSampleRate(44100);
				byte[] buf = new byte[2048 * 4];
				float[] mono = new float[2048];
				while (running) {
					int n = line.read(buf, 0, buf.length);
					int frames = n / 4;
					for (int i = 0; i < frames; i++) {
						int o = i * 4;
						short l = (short) ((buf[o] & 0xFF) | (buf[o + 1] << 8));
						short r = (short) ((buf[o + 2] & 0xFF) | (buf[o + 3] << 8));
						mono[i] = (l + r) / 65536f;
					}
					sink.accept(mono, frames);
				}
			} catch (Throwable t) {
				status = "Input error: " + t.getMessage();
				InvFxClient.LOGGER.warn("Audio input capture failed: {}", t.toString());
			} finally {
				if (line != null) {
					line.stop();
					line.close();
				}
			}
			try {
				Thread.sleep(3000);
			} catch (InterruptedException e) {
				break;
			}
		}
	}
}
