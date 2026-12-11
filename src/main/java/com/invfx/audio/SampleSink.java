package com.invfx.audio;

/** Receives captured audio as mono float samples in [-1, 1]. */
public interface SampleSink {
	void setSampleRate(int sampleRate);

	void accept(float[] mono, int count);
}
