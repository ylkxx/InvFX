package com.invfx.gui;

import com.invfx.InvFxClient;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.win32.StdCallLibrary;

import java.util.function.Consumer;

/** Native "Open file" dialog on Windows via comdlg32 (JNA, shipped with Minecraft). */
public final class FileDialogs {
	private FileDialogs() {
	}

	public static boolean isSupported() {
		return System.getProperty("os.name", "").toLowerCase().contains("win");
	}

	public interface Comdlg32 extends StdCallLibrary {
		Comdlg32 INSTANCE = Native.load("comdlg32", Comdlg32.class);

		boolean GetOpenFileNameW(OpenFileName ofn);
	}

	@Structure.FieldOrder({"lStructSize", "hwndOwner", "hInstance", "lpstrFilter", "lpstrCustomFilter",
			"nMaxCustFilter", "nFilterIndex", "lpstrFile", "nMaxFile", "lpstrFileTitle", "nMaxFileTitle",
			"lpstrInitialDir", "lpstrTitle", "Flags", "nFileOffset", "nFileExtension", "lpstrDefExt",
			"lCustData", "lpfnHook", "lpTemplateName", "pvReserved", "dwReserved", "FlagsEx"})
	public static class OpenFileName extends Structure {
		public int lStructSize;
		public Pointer hwndOwner;
		public Pointer hInstance;
		public WString lpstrFilter;
		public Pointer lpstrCustomFilter;
		public int nMaxCustFilter;
		public int nFilterIndex;
		public Pointer lpstrFile;
		public int nMaxFile;
		public Pointer lpstrFileTitle;
		public int nMaxFileTitle;
		public WString lpstrInitialDir;
		public WString lpstrTitle;
		public int Flags;
		public short nFileOffset;
		public short nFileExtension;
		public WString lpstrDefExt;
		public Pointer lCustData;
		public Pointer lpfnHook;
		public Pointer lpTemplateName;
		public Pointer pvReserved;
		public int dwReserved;
		public int FlagsEx;
	}

	private static final int OFN_NOCHANGEDIR = 0x00000008;
	private static final int OFN_PATHMUSTEXIST = 0x00000800;
	private static final int OFN_FILEMUSTEXIST = 0x00001000;
	private static final int OFN_EXPLORER = 0x00080000;

	/** Opens the dialog on a background thread; onResult gets the path (on that thread) or nothing if cancelled. */
	public static void openMediaFile(String title, Consumer<String> onResult) {
		Thread t = new Thread(() -> {
			Ole32.INSTANCE.CoInitializeEx(null, 0x2 /* COINIT_APARTMENTTHREADED */);
			try {
				int max = 4096;
				Memory buf = new Memory((long) max * 2);
				buf.clear();
				OpenFileName ofn = new OpenFileName();
				ofn.lStructSize = ofn.size();
				ofn.lpstrFilter = new WString(
						"Images, GIF, video\0*.png;*.jpg;*.jpeg;*.bmp;*.gif;*.mp4;*.webm;*.mkv;*.mov;*.avi;*.m4v;*.webp\0"
								+ "Images\0*.png;*.jpg;*.jpeg;*.bmp\0"
								+ "GIF\0*.gif\0"
								+ "Video\0*.mp4;*.webm;*.mkv;*.mov;*.avi;*.m4v\0"
								+ "All files\0*.*\0");
				ofn.nFilterIndex = 1;
				ofn.lpstrFile = buf;
				ofn.nMaxFile = max;
				ofn.lpstrTitle = new WString(title);
				ofn.Flags = OFN_EXPLORER | OFN_FILEMUSTEXIST | OFN_PATHMUSTEXIST | OFN_NOCHANGEDIR;
				if (Comdlg32.INSTANCE.GetOpenFileNameW(ofn)) {
					String path = buf.getWideString(0);
					if (!path.isBlank()) {
						onResult.accept(path);
					}
				}
			} catch (Throwable e) {
				InvFxClient.LOGGER.warn("File dialog failed: {}", e.toString());
			} finally {
				Ole32.INSTANCE.CoUninitialize();
			}
		}, "InvFX file dialog");
		t.setDaemon(true);
		t.start();
	}
}
