package com.invfx.audio;

/**
 * Keeps the most recent samples in a ring buffer and produces an FFT magnitude spectrum
 * and a waveform snapshot. Thread-safe: capture threads write, the render thread reads.
 */
public final class SpectrumAnalyzer implements SampleSink {
	public static final int FFT_SIZE = 2048;
	private static final int RING = 16384;

	private final float[] ring = new float[RING];
	private int writePos;            // guarded by this
	private long totalWritten;       // guarded by this
	private volatile int sampleRate = 48000;
	private volatile long lastSampleTime;

	// FFT work buffers (render thread only)
	private final float[] window = new float[FFT_SIZE];
	private final float[] re = new float[FFT_SIZE];
	private final float[] im = new float[FFT_SIZE];
	private final float[] magnitudes = new float[FFT_SIZE / 2 + 1];
	private final int[] bitrev = new int[FFT_SIZE];
	private final float[] cos = new float[FFT_SIZE / 2];
	private final float[] sin = new float[FFT_SIZE / 2];
	private long analyzedAt = -1;

	public SpectrumAnalyzer() {
		for (int i = 0; i < FFT_SIZE; i++) {
			window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / (FFT_SIZE - 1))); // Hann
		}
		int bits = Integer.numberOfTrailingZeros(FFT_SIZE);
		for (int i = 0; i < FFT_SIZE; i++) {
			bitrev[i] = Integer.reverse(i) >>> (32 - bits);
		}
		for (int i = 0; i < FFT_SIZE / 2; i++) {
			cos[i] = (float) Math.cos(-2 * Math.PI * i / FFT_SIZE);
			sin[i] = (float) Math.sin(-2 * Math.PI * i / FFT_SIZE);
		}
	}

	@Override
	public void setSampleRate(int sampleRate) {
		if (sampleRate > 0) {
			this.sampleRate = sampleRate;
		}
	}

	public int sampleRate() {
		return sampleRate;
	}

	@Override
	public synchronized void accept(float[] mono, int count) {
		for (int i = 0; i < count; i++) {
			ring[writePos] = mono[i];
			writePos = (writePos + 1) & (RING - 1);
		}
		totalWritten += count;
		lastSampleTime = System.currentTimeMillis();
	}

	/** True if no samples came in for a while (nothing playing / loopback silent). */
	public boolean isSilent() {
		return System.currentTimeMillis() - lastSampleTime > 250;
	}

	/** Copies the newest n samples (oldest first) into dst. */
	public synchronized void latest(float[] dst, int n) {
		int start = (writePos - n + RING) & (RING - 1);
		for (int i = 0; i < n; i++) {
			dst[i] = ring[(start + i) & (RING - 1)];
		}
	}

	private synchronized long written() {
		return totalWritten;
	}

	/**
	 * Returns the magnitude spectrum (FFT_SIZE/2+1 bins, linear amplitude ~0..1).
	 * Recomputed only when new samples arrived. Render thread.
	 */
	public float[] spectrum() {
		long w = written();
		if (w == analyzedAt) {
			return magnitudes;
		}
		analyzedAt = w;
		if (isSilent()) {
			java.util.Arrays.fill(magnitudes, 0f);
			return magnitudes;
		}
		latest(re, FFT_SIZE);
		for (int i = 0; i < FFT_SIZE; i++) {
			re[i] *= window[i];
			im[i] = 0f;
		}
		fft(re, im);
		float norm = 4f / FFT_SIZE; // Hann window coherent gain 0.5, one-sided spectrum x2
		for (int i = 0; i <= FFT_SIZE / 2; i++) {
			magnitudes[i] = (float) Math.sqrt(re[i] * re[i] + im[i] * im[i]) * norm;
		}
		return magnitudes;
	}

	/** Frequency of an FFT bin. */
	public float binFrequency(int bin) {
		return bin * sampleRate / (float) FFT_SIZE;
	}

	private void fft(float[] xr, float[] xi) {
		int n = FFT_SIZE;
		for (int i = 0; i < n; i++) {
			int j = bitrev[i];
			if (j > i) {
				float t = xr[i];
				xr[i] = xr[j];
				xr[j] = t;
				t = xi[i];
				xi[i] = xi[j];
				xi[j] = t;
			}
		}
		for (int size = 2; size <= n; size <<= 1) {
			int half = size >> 1;
			int step = n / size;
			for (int start = 0; start < n; start += size) {
				for (int k = 0; k < half; k++) {
					float wr = cos[k * step], wi = sin[k * step];
					int a = start + k, b = a + half;
					float tr = xr[b] * wr - xi[b] * wi;
					float ti = xr[b] * wi + xi[b] * wr;
					xr[b] = xr[a] - tr;
					xi[b] = xi[a] - ti;
					xr[a] += tr;
					xi[a] += ti;
				}
			}
		}
	}

	/**
	 * Groups the spectrum into `bands` logarithmic bands between fMin and fMax and converts to 0..1
	 * using a dB scale (-60 dB .. 0 dB), multiplied by gain.
	 */
	public void bands(float[] out, int bands, float fMin, float fMax, float gain) {
		float[] mag = spectrum();
		int maxBin = FFT_SIZE / 2;
		fMax = Math.min(fMax, sampleRate / 2f);
		double logMin = Math.log(fMin), logMax = Math.log(Math.max(fMin * 2, fMax));
		for (int b = 0; b < bands; b++) {
			double f0 = Math.exp(logMin + (logMax - logMin) * b / bands);
			double f1 = Math.exp(logMin + (logMax - logMin) * (b + 1) / bands);
			int i0 = (int) Math.floor(f0 * FFT_SIZE / sampleRate);
			int i1 = (int) Math.ceil(f1 * FFT_SIZE / sampleRate);
			i0 = Math.max(1, Math.min(maxBin, i0));
			i1 = Math.max(i0 + 1, Math.min(maxBin + 1, i1));
			float peak = 0f;
			for (int i = i0; i < i1; i++) {
				peak = Math.max(peak, mag[i]);
			}
			// slight high-frequency tilt so music doesn't look bass-only
			double tilt = 1.0 + 0.35 * b / Math.max(1, bands - 1);
			double db = 20 * Math.log10(peak * tilt + 1e-9);
			float v = (float) ((db + 60.0) / 60.0) * gain;
			out[b] = Math.max(0f, Math.min(1f, v));
		}
	}
}
