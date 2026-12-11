package com.invfx.media;

import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Decodes PNG / JPG / BMP / GIF (incl. animated GIF with correct frame disposal) into ARGB frames.
 * Pure Java (javax.imageio), runs on a background thread.
 */
public final class ImageDecoder {
	/** Max size of a static image texture. */
	public static final int MAX_STATIC = 1920;
	/** Budget for all GIF frames together (bytes of ARGB). */
	private static final long GIF_BUDGET_BYTES = 192L * 1024 * 1024;
	private static final int GIF_MAX_SIDE = 960;
	private static final int GIF_MAX_FRAMES = 600;

	private ImageDecoder() {
	}

	/** Decoded frames; for a static image there is one frame and delays[0] = 0. */
	public record Frames(int width, int height, int[][] argb, int[] delaysMs) {
		public boolean animated() {
			return argb.length > 1;
		}
	}

	public static Frames decode(File file) throws IOException {
		String name = file.getName().toLowerCase();
		if (name.endsWith(".gif")) {
			return decodeGif(file);
		}
		BufferedImage img = ImageIO.read(file);
		if (img == null) {
			throw new IOException("unsupported image format");
		}
		BufferedImage scaled = scaleToFit(img, MAX_STATIC, MAX_STATIC);
		return new Frames(scaled.getWidth(), scaled.getHeight(), new int[][]{toArgb(scaled)}, new int[]{0});
	}

	// ------------------------------------------------------------------ GIF

	public static Frames decodeGif(File file) throws IOException {
		Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
		if (!readers.hasNext()) {
			throw new IOException("no GIF reader");
		}
		ImageReader reader = readers.next();
		try (ImageInputStream in = ImageIO.createImageInputStream(file)) {
			if (in == null) {
				throw new IOException("cannot open " + file);
			}
			reader.setInput(in, false);
			int count = Math.min(reader.getNumImages(true), GIF_MAX_FRAMES);
			if (count <= 0) {
				throw new IOException("empty GIF");
			}

			// Logical screen size
			int canvasW = -1, canvasH = -1;
			IIOMetadata streamMeta = reader.getStreamMetadata();
			if (streamMeta != null) {
				Node root = streamMeta.getAsTree("javax_imageio_gif_stream_1.0");
				Node lsd = child(root, "LogicalScreenDescriptor");
				if (lsd != null) {
					canvasW = intAttr(lsd, "logicalScreenWidth", -1);
					canvasH = intAttr(lsd, "logicalScreenHeight", -1);
				}
			}
			if (canvasW <= 0 || canvasH <= 0) {
				BufferedImage first = reader.read(0);
				canvasW = first.getWidth();
				canvasH = first.getHeight();
			}

			// Output size so that all frames fit the memory budget
			double scale = Math.min(1.0, Math.min(GIF_MAX_SIDE / (double) canvasW, GIF_MAX_SIDE / (double) canvasH));
			double maxPixelsPerFrame = GIF_BUDGET_BYTES / 4.0 / count;
			if (canvasW * scale * canvasH * scale > maxPixelsPerFrame) {
				scale = Math.sqrt(maxPixelsPerFrame / (canvasW * (double) canvasH));
			}
			int outW = Math.max(1, (int) Math.round(canvasW * scale));
			int outH = Math.max(1, (int) Math.round(canvasH * scale));

			BufferedImage canvas = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
			List<int[]> frames = new ArrayList<>(count);
			List<Integer> delays = new ArrayList<>(count);

			for (int i = 0; i < count; i++) {
				BufferedImage frame;
				try {
					frame = reader.read(i);
				} catch (IOException | RuntimeException e) {
					if (frames.isEmpty()) throw e;
					break; // truncated GIF: keep what we have
				}
				IIOMetadata meta = reader.getImageMetadata(i);
				Node root = meta.getAsTree("javax_imageio_gif_image_1.0");
				Node desc = child(root, "ImageDescriptor");
				Node gce = child(root, "GraphicControlExtension");
				int fx = desc != null ? intAttr(desc, "imageLeftPosition", 0) : 0;
				int fy = desc != null ? intAttr(desc, "imageTopPosition", 0) : 0;
				int delayCs = gce != null ? intAttr(gce, "delayTime", 10) : 10;
				String disposal = gce != null ? strAttr(gce, "disposalMethod", "none") : "none";

				BufferedImage before = null;
				if ("restoreToPrevious".equals(disposal)) {
					before = copy(canvas);
				}

				Graphics2D g = canvas.createGraphics();
				g.drawImage(frame, fx, fy, null);
				g.dispose();

				BufferedImage out = (outW == canvasW && outH == canvasH) ? canvas : scale(canvas, outW, outH);
				frames.add(toArgb(out));
				// Browsers treat 0-1 cs delays as 100 ms
				delays.add(delayCs <= 1 ? 100 : delayCs * 10);

				if ("restoreToBackgroundColor".equals(disposal)) {
					Graphics2D cg = canvas.createGraphics();
					cg.setComposite(AlphaComposite.Clear);
					cg.fillRect(fx, fy, frame.getWidth(), frame.getHeight());
					cg.dispose();
				} else if (before != null) {
					canvas = before;
				}
			}

			int[][] arr = frames.toArray(new int[0][]);
			int[] d = new int[delays.size()];
			for (int i = 0; i < d.length; i++) d[i] = delays.get(i);
			return new Frames(outW, outH, arr, d);
		} finally {
			reader.dispose();
		}
	}

	// ------------------------------------------------------------------ helpers

	public static BufferedImage scaleToFit(BufferedImage img, int maxW, int maxH) {
		double s = Math.min(1.0, Math.min(maxW / (double) img.getWidth(), maxH / (double) img.getHeight()));
		if (s >= 1.0 && img.getType() == BufferedImage.TYPE_INT_ARGB) {
			return img;
		}
		int w = Math.max(1, (int) Math.round(img.getWidth() * s));
		int h = Math.max(1, (int) Math.round(img.getHeight() * s));
		// progressive halving for good quality on large downscales
		BufferedImage cur = img;
		int cw = img.getWidth(), ch = img.getHeight();
		while (cw / 2 >= w && ch / 2 >= h) {
			cw /= 2;
			ch /= 2;
			cur = scale(cur, cw, ch);
		}
		return scale(cur, w, h);
	}

	private static BufferedImage scale(BufferedImage src, int w, int h) {
		BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = dst.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
		g.drawImage(src, 0, 0, w, h, null);
		g.dispose();
		return dst;
	}

	private static BufferedImage copy(BufferedImage src) {
		BufferedImage dst = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = dst.createGraphics();
		g.setComposite(AlphaComposite.Src);
		g.drawImage(src, 0, 0, null);
		g.dispose();
		return dst;
	}

	private static int[] toArgb(BufferedImage img) {
		int w = img.getWidth(), h = img.getHeight();
		return img.getRGB(0, 0, w, h, null, 0, w);
	}

	private static Node child(Node parent, String name) {
		if (parent == null) return null;
		for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (name.equals(n.getNodeName())) return n;
		}
		return null;
	}

	private static String strAttr(Node node, String name, String def) {
		NamedNodeMap attrs = node.getAttributes();
		if (attrs == null) return def;
		Node a = attrs.getNamedItem(name);
		return a == null ? def : a.getNodeValue();
	}

	private static int intAttr(Node node, String name, int def) {
		try {
			return Integer.parseInt(strAttr(node, name, String.valueOf(def)));
		} catch (NumberFormatException e) {
			return def;
		}
	}
}
