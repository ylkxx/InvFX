package com.invfx.audio;

public interface AudioCapture {
	void start();

	void stop();

	/** Human-readable state for the settings screen. */
	String status();
}
