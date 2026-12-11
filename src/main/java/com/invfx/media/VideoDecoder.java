package com.invfx.media;

import com.invfx.InvFxClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Plays a video (local file or URL) through an external ffmpeg process that outputs raw RGBA frames
 * on stdout at real-time speed. No native libraries in the mod — the user only needs ffmpeg installed.
 */
public final class VideoDecoder {
	private final String input;
	private final String ffmpeg;
	private final boolean loop;
	private final int maxHeight;

	private volatile int width;
	private volatile int height;
	private volatile Process process;
	private volatile Thread reader;
	private volatile boolean running;
	private volatile int generation;
	private volatile String error;

	private final Object lock = new Object();
	private byte[] latest;            // guarded by lock
	private final AtomicLong frameCounter = new AtomicLong();

	public VideoDecoder(String input, String ffmpeg, boolean loop, int maxHeight) {
		this.input = input;
		this.ffmpeg = resolveFfmpeg(ffmpeg);
		this.loop = loop;
		this.maxHeight = maxHeight;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	public String error() {
		return error;
	}

	public boolean isRunning() {
		return running;
	}

	public long frameCount() {
		return frameCounter.get();
	}

	/** Copies the newest frame into dst (width*height*4) if there is one; returns false if none yet. */
	public boolean copyLatest(byte[] dst) {
		synchronized (lock) {
			if (latest == null || latest.length != dst.length) {
				return false;
			}
			System.arraycopy(latest, 0, dst, 0, dst.length);
			return true;
		}
	}

	/** Blocking: probes the size of the video. Call from a background thread. */
	public void probe() throws IOException {
		int[] size = probeSize();
		int w = size[0], h = size[1];
		if (h > maxHeight) {
			w = (int) Math.round(w * (maxHeight / (double) h));
			h = maxHeight;
		}
		// even sizes keep every encoder/scaler happy
		this.width = Math.max(2, w & ~1);
		this.height = Math.max(2, h & ~1);
	}

	public synchronized void start() {
		if (running) {
			return;
		}
		running = true;
		error = null;
		final int gen = ++generation;
		Thread t = new Thread(() -> runLoop(gen), "InvFX video");
		t.setDaemon(true);
		reader = t;
		t.start();
	}

	public synchronized void stop() {
		running = false;
		generation++;
		Process p = process;
		if (p != null) {
			p.destroyForcibly();
		}
		Thread t = reader;
		if (t != null) {
			t.interrupt();
		}
	}

	private boolean isUrl() {
		String s = input.toLowerCase();
		return s.startsWith("http://") || s.startsWith("https://") || s.contains("://");
	}

	private boolean alive(int gen) {
		return running && generation == gen;
	}

	private void runLoop(int gen) {
		while (alive(gen)) {
			try {
				playOnce(gen);
			} catch (Exception e) {
				if (alive(gen)) {
					error = e.getMessage();
					InvFxClient.LOGGER.warn("Video playback failed: {}", e.toString());
				}
			}
			if (!alive(gen) || !loop) {
				break;
			}
			// local files loop inside ffmpeg; this handles streams/URLs that ended or failed
			try {
				Thread.sleep(error == null ? 200 : 3000);
			} catch (InterruptedException e) {
				break;
			}
		}
		if (generation == gen) {
			running = false;
		}
	}

	private void playOnce(int gen) throws IOException, InterruptedException {
		List<String> cmd = new ArrayList<>();
		cmd.add(ffmpeg);
		cmd.addAll(List.of("-hide_banner", "-loglevel", "error", "-nostdin"));
		if (loop && !isUrl()) {
			cmd.addAll(List.of("-stream_loop", "-1"));
		}
		cmd.addAll(List.of("-hwaccel", "auto"));
		cmd.add("-re");
		cmd.addAll(List.of("-i", input));
		cmd.addAll(List.of(
				"-an", "-sn",
				"-vf", "scale=" + width + ":" + height + ":flags=bilinear,fps=30,format=rgba",
				"-pix_fmt", "rgba",
				"-f", "rawvideo",
				"pipe:1"
		));
		ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.redirectError(ProcessBuilder.Redirect.PIPE);
		Process p = pb.start();
		process = p;
		drainStderr(p);

		int frameSize = width * height * 4;
		byte[] buf = new byte[frameSize];
		try (InputStream in = p.getInputStream()) {
			while (alive(gen)) {
				int off = 0;
				while (off < frameSize) {
					int n = in.read(buf, off, frameSize - off);
					if (n < 0) {
						return; // end of stream
					}
					off += n;
				}
				synchronized (lock) {
					if (latest == null || latest.length != frameSize) {
						latest = new byte[frameSize];
					}
					System.arraycopy(buf, 0, latest, 0, frameSize);
				}
				frameCounter.incrementAndGet();
				error = null;
			}
		} finally {
			p.destroyForcibly();
			p.waitFor(2, TimeUnit.SECONDS);
		}
	}

	private void drainStderr(Process p) {
		Thread t = new Thread(() -> {
			try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = r.readLine()) != null) {
					if (!line.isBlank()) {
						error = line.trim();
						InvFxClient.LOGGER.debug("ffmpeg: {}", line);
					}
				}
			} catch (IOException ignored) {
			}
		}, "InvFX ffmpeg stderr");
		t.setDaemon(true);
		t.start();
	}

	private int[] probeSize() throws IOException {
		String probe = ffprobePath();
		if (probe != null) {
			try {
				Process p = new ProcessBuilder(probe, "-v", "error", "-select_streams", "v:0",
						"-show_entries", "stream=width,height", "-of", "csv=p=0:s=x", input)
						.redirectErrorStream(true).start();
				String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
				p.waitFor(15, TimeUnit.SECONDS);
				for (String line : out.split("\\R")) {
					String[] parts = line.trim().split("x");
					if (parts.length >= 2) {
						try {
							int w = Integer.parseInt(parts[0].trim());
							int h = Integer.parseInt(parts[1].trim());
							if (w > 0 && h > 0) {
								return new int[]{w, h};
							}
						} catch (NumberFormatException ignored) {
						}
					}
				}
				InvFxClient.LOGGER.warn("ffprobe gave no size for {}: {}", input, out);
			} catch (IOException | InterruptedException e) {
				InvFxClient.LOGGER.warn("ffprobe failed: {}", e.toString());
			}
		}
		return probeWithFfmpeg();
	}

	/** Fallback: parse "Stream #0:0 ... Video: ..., 1920x1080" from ffmpeg -i output. */
	private int[] probeWithFfmpeg() throws IOException {
		Process p = new ProcessBuilder(ffmpeg, "-hide_banner", "-nostdin", "-i", input)
				.redirectErrorStream(true).start();
		String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		java.util.regex.Matcher m = java.util.regex.Pattern
				.compile("Video:.*?(\\d{2,5})x(\\d{2,5})").matcher(out);
		if (m.find()) {
			return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))};
		}
		throw new IOException("ffmpeg could not read a video stream from the source");
	}

	private String ffprobePath() {
		// "ffmpeg" -> "ffprobe", "C:\\tools\\ffmpeg.exe" -> "C:\\tools\\ffprobe.exe"
		try {
			Path p = Path.of(ffmpeg);
			String name = p.getFileName().toString();
			String probeName = name.replace("ffmpeg", "ffprobe");
			if (probeName.equals(name)) {
				return null;
			}
			Path parent = p.getParent();
			if (parent == null) {
				return probeName; // from PATH
			}
			Path probe = parent.resolve(probeName);
			return Files.exists(probe) ? probe.toString() : null;
		} catch (Exception e) {
			return null;
		}
	}

	/**
	 * "ffmpeg" from PATH may be invisible to a launcher started before ffmpeg was installed;
	 * fall back to the winget links folder in that case.
	 */
	public static String resolveFfmpeg(String ffmpeg) {
		if (!"ffmpeg".equals(ffmpeg) || canRun(ffmpeg)) {
			return ffmpeg;
		}
		String local = System.getenv("LOCALAPPDATA");
		if (local != null) {
			Path link = Path.of(local, "Microsoft", "WinGet", "Links", "ffmpeg.exe");
			if (Files.exists(link)) {
				return link.toString();
			}
		}
		return ffmpeg;
	}

	/** Checks that the configured ffmpeg can be started. */
	public static boolean ffmpegAvailable(String ffmpeg) {
		return canRun(resolveFfmpeg(ffmpeg));
	}

	private static boolean canRun(String ffmpeg) {
		try {
			Process p = new ProcessBuilder(ffmpeg, "-version").redirectErrorStream(true).start();
			p.getInputStream().readAllBytes();
			return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
		} catch (Exception e) {
			return false;
		}
	}
}
