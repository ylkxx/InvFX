package com.invfx.audio;

import com.invfx.InvFxClient;
import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Guid;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Captures "what you hear" on Windows through WASAPI loopback on the default output device.
 * Pure JNA (shipped with Minecraft) — COM interfaces are called through their vtables.
 */
public final class WasapiLoopbackCapture implements AudioCapture {
	private static final Guid.CLSID CLSID_MMDeviceEnumerator = new Guid.CLSID("{BCDE0395-E52F-467C-8E3D-C4579291692E}");
	private static final Guid.IID IID_IMMDeviceEnumerator = new Guid.IID("{A95664D2-9614-4F35-A746-DE8DB63617E6}");
	private static final Guid.IID IID_IAudioClient = new Guid.IID("{1CB9AD4C-DBFA-4C32-B178-C2F568A703B2}");
	private static final Guid.IID IID_IAudioCaptureClient = new Guid.IID("{C8ADBD64-E71E-48A0-A4DE-185C395CD317}");

	private static final int CLSCTX_ALL = 0x17;
	private static final int COINIT_MULTITHREADED = 0x0;
	private static final int E_RENDER = 0;
	private static final int E_CONSOLE = 0;
	private static final int AUDCLNT_SHAREMODE_SHARED = 0;
	private static final int AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
	private static final int AUDCLNT_BUFFERFLAGS_SILENT = 0x2;
	private static final long BUFFER_100NS = 2_000_000L; // 200 ms

	// vtable indices (IUnknown occupies 0..2)
	private static final int RELEASE = 2;
	private static final int ENUM_ENUM_AUDIO_ENDPOINTS = 3;
	private static final int ENUM_GET_DEFAULT_ENDPOINT = 4;
	private static final int COLLECTION_GET_COUNT = 3;
	private static final int COLLECTION_ITEM = 4;
	private static final int DEVICE_ACTIVATE = 3;
	private static final int DEVICE_OPEN_PROPERTY_STORE = 4;
	private static final int PROPSTORE_GET_VALUE = 5;
	private static final int DEVICE_STATE_ACTIVE = 1;
	private static final int STGM_READ = 0;
	private static final short VT_LPWSTR = 31;

	/** Output devices seen by the last capture session (for the settings tooltip). */
	private static volatile List<String> outputDevices = List.of();

	public static List<String> outputDevices() {
		return outputDevices;
	}
	private static final int CLIENT_INITIALIZE = 3;
	private static final int CLIENT_GET_MIX_FORMAT = 8;
	private static final int CLIENT_START = 10;
	private static final int CLIENT_STOP = 11;
	private static final int CLIENT_GET_SERVICE = 14;
	private static final int CAPTURE_GET_BUFFER = 3;
	private static final int CAPTURE_RELEASE_BUFFER = 4;
	private static final int CAPTURE_GET_NEXT_PACKET_SIZE = 5;

	private final SampleSink sink;
	private final String wantedDevice;
	private volatile boolean running;
	private volatile String status = "";
	private Thread thread;

	public WasapiLoopbackCapture(SampleSink sink, String wantedDevice) {
		this.sink = sink;
		this.wantedDevice = wantedDevice == null ? "" : wantedDevice.trim();
	}

	public static boolean isSupported() {
		return System.getProperty("os.name", "").toLowerCase().contains("win");
	}

	@Override
	public synchronized void start() {
		if (running) return;
		running = true;
		thread = new Thread(this::run, "InvFX WASAPI loopback");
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

	private void run() {
		WinNT.HRESULT init = Ole32.INSTANCE.CoInitializeEx(null, COINIT_MULTITHREADED);
		try {
			while (running) {
				try {
					captureSession();
				} catch (InterruptedException e) {
					break;
				} catch (Throwable t) {
					status = "WASAPI: " + t.getMessage();
					InvFxClient.LOGGER.warn("WASAPI loopback error: {}", t.toString());
				}
				// device changed / unplugged / error: retry
				try {
					Thread.sleep(1500);
				} catch (InterruptedException e) {
					break;
				}
			}
		} finally {
			if (init != null && init.intValue() >= 0) {
				Ole32.INSTANCE.CoUninitialize();
			}
		}
	}

	private void captureSession() throws InterruptedException {
		Pointer enumerator = null, device = null, client = null, capture = null, format = null;
		boolean started = false;
		try {
			PointerByReference pp = new PointerByReference();
			check(Ole32.INSTANCE.CoCreateInstance(CLSID_MMDeviceEnumerator, null, CLSCTX_ALL, IID_IMMDeviceEnumerator, pp).intValue(), "CoCreateInstance");
			enumerator = pp.getValue();

			device = pickDevice(enumerator);
			String deviceName = friendlyName(device);

			pp = new PointerByReference();
			check(call(device, DEVICE_ACTIVATE, IID_IAudioClient, CLSCTX_ALL, null, pp), "Activate");
			client = pp.getValue();

			pp = new PointerByReference();
			check(call(client, CLIENT_GET_MIX_FORMAT, pp), "GetMixFormat");
			format = pp.getValue();

			int tag = format.getShort(0) & 0xFFFF;
			int channels = format.getShort(2) & 0xFFFF;
			int rate = format.getInt(4);
			int bits = format.getShort(14) & 0xFFFF;
			boolean isFloat;
			if (tag == 0xFFFE) { // WAVE_FORMAT_EXTENSIBLE: SubFormat GUID Data1 at offset 24
				isFloat = format.getInt(24) == 3;
			} else {
				isFloat = tag == 3;
			}

			check(call(client, CLIENT_INITIALIZE, AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK,
					BUFFER_100NS, 0L, format, null), "Initialize");

			pp = new PointerByReference();
			check(call(client, CLIENT_GET_SERVICE, IID_IAudioCaptureClient, pp), "GetService");
			capture = pp.getValue();

			check(call(client, CLIENT_START), "Start");
			started = true;
			sink.setSampleRate(rate);
			String format0 = deviceName + " · " + rate + " Hz, " + channels + " ch, " + (isFloat ? "float" : bits + "-bit");
			status = "WASAPI: " + format0;
			InvFxClient.LOGGER.info("WASAPI loopback started: {}", format0);
			long statWindowStart = System.currentTimeMillis();
			long framesInWindow = 0;
			float peakInWindow = 0f;

			float[] mono = new float[0];
			IntByReference packet = new IntByReference();
			IntByReference frames = new IntByReference();
			IntByReference flags = new IntByReference();
			PointerByReference data = new PointerByReference();

			while (running) {
				Thread.sleep(10);
				long now = System.currentTimeMillis();
				if (now - statWindowStart >= 1000) {
					String signal;
					if (framesInWindow == 0) {
						signal = "no data (nothing playing on this device?)";
					} else if (peakInWindow < 1e-6f) {
						signal = "silence";
					} else {
						signal = String.format(Locale.ROOT, "peak %.0f dB", 20 * Math.log10(peakInWindow));
					}
					status = "WASAPI: " + format0 + " · " + signal;
					statWindowStart = now;
					framesInWindow = 0;
					peakInWindow = 0f;
				}
				check(call(capture, CAPTURE_GET_NEXT_PACKET_SIZE, packet), "GetNextPacketSize");
				while (packet.getValue() > 0 && running) {
					check(call(capture, CAPTURE_GET_BUFFER, data, frames, flags, null, null), "GetBuffer");
					int n = frames.getValue();
					if (mono.length < n) mono = new float[Math.max(n, 4096)];
					if ((flags.getValue() & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || data.getValue() == null) {
						java.util.Arrays.fill(mono, 0, n, 0f);
					} else {
						toMono(data.getValue(), n, channels, bits, isFloat, mono);
					}
					call(capture, CAPTURE_RELEASE_BUFFER, n);
					sink.accept(mono, n);
					framesInWindow += n;
					for (int i = 0; i < n; i++) peakInWindow = Math.max(peakInWindow, Math.abs(mono[i]));
					check(call(capture, CAPTURE_GET_NEXT_PACKET_SIZE, packet), "GetNextPacketSize");
				}
			}
		} finally {
			if (started && client != null) call(client, CLIENT_STOP);
			if (format != null) Ole32.INSTANCE.CoTaskMemFree(format);
			release(capture);
			release(client);
			release(device);
			release(enumerator);
		}
	}

	/**
	 * Multichannel (5.1/7.1 virtual surround) devices usually carry stereo content in front L/R only,
	 * so we mix only the first two channels instead of averaging all of them (which would make it ~4x quieter).
	 */
	private static void toMono(Pointer p, int frames, int channels, int bits, boolean isFloat, float[] out) {
		toMonoAll(p, frames, channels, bits, isFloat, out);
	}

	private static void toMonoAll(Pointer p, int frames, int channels, int bits, boolean isFloat, float[] out) {
		int total = frames * channels;
		int use = Math.min(2, channels);
		if (isFloat && bits == 32) {
			float[] s = p.getFloatArray(0, total);
			for (int i = 0; i < frames; i++) {
				float sum = 0;
				for (int c = 0; c < use; c++) sum += s[i * channels + c];
				out[i] = sum / use;
			}
		} else if (bits == 16) {
			short[] s = p.getShortArray(0, total);
			for (int i = 0; i < frames; i++) {
				float sum = 0;
				for (int c = 0; c < use; c++) sum += s[i * channels + c] / 32768f;
				out[i] = sum / use;
			}
		} else if (bits == 32) {
			int[] s = p.getIntArray(0, total);
			for (int i = 0; i < frames; i++) {
				float sum = 0;
				for (int c = 0; c < use; c++) sum += s[i * channels + c] / 2147483648f;
				out[i] = sum / use;
			}
		} else if (bits == 24) {
			byte[] b = p.getByteArray(0, total * 3);
			for (int i = 0; i < frames; i++) {
				float sum = 0;
				for (int c = 0; c < use; c++) {
					int o = (i * channels + c) * 3;
					int v = (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | (b[o + 2] << 16);
					sum += v / 8388608f;
				}
				out[i] = sum / use;
			}
		} else {
			java.util.Arrays.fill(out, 0, frames, 0f);
		}
	}

	/** Default output device, or the first active one whose name contains wantedDevice. Also refreshes the device list. */
	private Pointer pickDevice(Pointer enumerator) {
		Pointer chosen = null;
		List<String> names = new ArrayList<>();
		String wanted = wantedDevice.toLowerCase(Locale.ROOT);
		PointerByReference ppColl = new PointerByReference();
		if (call(enumerator, ENUM_ENUM_AUDIO_ENDPOINTS, E_RENDER, DEVICE_STATE_ACTIVE, ppColl) >= 0) {
			Pointer coll = ppColl.getValue();
			try {
				IntByReference count = new IntByReference();
				call(coll, COLLECTION_GET_COUNT, count);
				for (int i = 0; i < count.getValue(); i++) {
					PointerByReference ppDev = new PointerByReference();
					if (call(coll, COLLECTION_ITEM, i, ppDev) < 0) continue;
					Pointer dev = ppDev.getValue();
					String name = friendlyName(dev);
					names.add(name);
					if (chosen == null && !wanted.isEmpty() && name.toLowerCase(Locale.ROOT).contains(wanted)) {
						chosen = dev; // keep the reference
					} else {
						release(dev);
					}
				}
			} finally {
				release(coll);
			}
		}
		outputDevices = List.copyOf(names);
		if (chosen != null) {
			return chosen;
		}
		PointerByReference pp = new PointerByReference();
		check(call(enumerator, ENUM_GET_DEFAULT_ENDPOINT, E_RENDER, E_CONSOLE, pp), "GetDefaultAudioEndpoint");
		return pp.getValue();
	}

	/** PKEY_Device_FriendlyName of an IMMDevice, e.g. "Speakers (Realtek(R) Audio)". */
	private static String friendlyName(Pointer device) {
		PointerByReference ppStore = new PointerByReference();
		if (call(device, DEVICE_OPEN_PROPERTY_STORE, STGM_READ, ppStore) < 0) {
			return "?";
		}
		Pointer store = ppStore.getValue();
		try {
			Memory key = new Memory(20); // PROPERTYKEY {a45c254e-df1c-4efd-8020-67d146a850e0}, 14
			key.setInt(0, 0xa45c254e);
			key.setShort(4, (short) 0xdf1c);
			key.setShort(6, (short) 0x4efd);
			byte[] d4 = {(byte) 0x80, 0x20, 0x67, (byte) 0xd1, 0x46, (byte) 0xa8, 0x50, (byte) 0xe0};
			key.write(8, d4, 0, 8);
			key.setInt(16, 14);
			Memory pv = new Memory(24); // PROPVARIANT
			pv.clear();
			if (call(store, PROPSTORE_GET_VALUE, key, pv) < 0) {
				return "?";
			}
			String name = "?";
			if (pv.getShort(0) == VT_LPWSTR) {
				Pointer str = pv.getPointer(8);
				if (str != null) name = str.getWideString(0);
			}
			try {
				Function.getFunction("ole32", "PropVariantClear").invokeInt(new Object[]{pv});
			} catch (Throwable ignored) {
			}
			return name;
		} finally {
			release(store);
		}
	}

	/** Calls a COM method by vtable index; returns the HRESULT. */
	private static int call(Pointer iface, int index, Object... args) {
		Pointer vtable = iface.getPointer(0);
		Function f = Function.getFunction(vtable.getPointer((long) index * Native.POINTER_SIZE), Function.ALT_CONVENTION);
		Object[] full = new Object[args.length + 1];
		full[0] = iface;
		System.arraycopy(args, 0, full, 1, args.length);
		return f.invokeInt(full);
	}

	private static void release(Pointer iface) {
		if (iface != null) {
			try {
				call(iface, RELEASE);
			} catch (Throwable ignored) {
			}
		}
	}

	private static void check(int hr, String what) {
		if (hr < 0) {
			throw new IllegalStateException(what + " failed: 0x" + Integer.toHexString(hr));
		}
	}
}
