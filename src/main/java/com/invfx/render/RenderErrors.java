package com.invfx.render;

import com.invfx.InvFxClient;

import java.util.HashSet;
import java.util.Set;

/** Logs a rendering error once per place instead of every frame and never lets it crash the game. */
public final class RenderErrors {
	private static final Set<String> REPORTED = new HashSet<>();

	private RenderErrors() {
	}

	public static void report(String where, Throwable t) {
		if (REPORTED.add(where)) {
			InvFxClient.LOGGER.error("InvFX rendering error in '{}' (logged once)", where, t);
		}
	}
}
