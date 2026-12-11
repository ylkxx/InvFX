package com.invfx.media;

import com.invfx.InvFxClient;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/**
 * A GPU texture whose pixels we replace at runtime (static image, GIF frames, video frames).
 * Must be created and updated on the render thread.
 */
public final class DynamicImage {
	private static int counter = 0;

	private final Identifier id;
	private final int width;
	private final int height;
	private final DynamicTexture texture;

	public DynamicImage(int width, int height) {
		this.width = width;
		this.height = height;
		this.id = InvFxClient.id("media/" + (counter++));
		NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
		this.texture = new DynamicTexture(() -> "InvFX " + id, image);
		Minecraft.getInstance().getTextureManager().register(id, texture);
	}

	public Identifier id() {
		return id;
	}

	public int width() {
		return width;
	}

	public int height() {
		return height;
	}

	/** Pixels as 0xAARRGGBB, row-major, exactly width*height entries. */
	public void setArgb(int[] argb) {
		NativeImage img = texture.getPixels();
		if (img == null) {
			return;
		}
		int i = 0;
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				img.setPixel(x, y, argb[i++]);
			}
		}
		texture.upload();
	}

	/** Pixels as raw R,G,B,A bytes (ffmpeg -pix_fmt rgba), exactly width*height*4 bytes. */
	public void setRgbaBytes(byte[] rgba) {
		NativeImage img = texture.getPixels();
		if (img == null) {
			return;
		}
		int i = 0;
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int r = rgba[i] & 0xFF, g = rgba[i + 1] & 0xFF, b = rgba[i + 2] & 0xFF, a = rgba[i + 3] & 0xFF;
				img.setPixel(x, y, (a << 24) | (r << 16) | (g << 8) | b);
				i += 4;
			}
		}
		texture.upload();
	}

	public void close() {
		try {
			texture.close();
		} catch (Throwable t) {
			InvFxClient.LOGGER.debug("Closing texture {} failed", id, t);
		}
	}
}
