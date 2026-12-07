package dev.helium.baker;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

/**
 * Runs after Fabric resolved mods, remapped the game and initialized Mixin, but before
 * Minecraft's main method: the exact moment every transformation is known and none has
 * had to be paid for at play time yet.
 */
public final class HeliumBakerEntrypoint implements PreLaunchEntrypoint {
	@Override
	public void onPreLaunch() {
		if (Boolean.getBoolean("helium.bake.disable")) return;

		// Launchers like Zalith run the JVM inside the app process and copy stdout through a pipe;
		// if Android kills the process, the tail of that log is lost. Keep our own, synced per line.
		PrintStream origOut = System.out;
		PrintStream origErr = System.err;
		FileOutputStream file = openLog();

		if (file != null) {
			System.setOut(new PrintStream(new Tee(origOut, file), true));
			System.setErr(new PrintStream(new Tee(origErr, file), true));
		}

		Runtime rt = Runtime.getRuntime();
		System.out.println("[Helium] baker " + Baker.VERSION + " started " + LocalDateTime.now()
				+ " | java " + System.getProperty("java.version") + " " + System.getProperty("os.arch")
				+ " | max heap " + rt.maxMemory() / 1048576 + " MB, cpus " + rt.availableProcessors());
		int code;

		try {
			code = new Baker(BakeSettings.fromSystemProperties()).run() ? 0 : 1;
		} catch (Throwable t) {
			System.err.println("[Helium] bake FAILED");
			t.printStackTrace();
			code = 2;
		}

		System.out.println("[Helium] baker finished with exit code " + code);

		if (Boolean.getBoolean("helium.bake.continue")) {
			System.out.println("[Helium] helium.bake.continue=true: continuing into normal Fabric launch");
			System.setOut(origOut);
			System.setErr(origErr);
			return;
		}

		System.out.flush();
		System.err.flush();
		System.exit(code);
	}

	private static FileOutputStream openLog() {
		try {
			Path dir = FabricLoader.getInstance().getGameDir().resolve("helium");
			Files.createDirectories(dir);
			return new FileOutputStream(dir.resolve("bake.log").toFile(), false);
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Writes to the original stream and to the log file, forcing the file to disk on every line. */
	private static final class Tee extends OutputStream {
		private final OutputStream a;
		private final FileOutputStream b;

		Tee(OutputStream a, FileOutputStream b) {
			this.a = a;
			this.b = b;
		}

		@Override
		public synchronized void write(int c) throws IOException {
			a.write(c);
			b.write(c);
			if (c == '\n') sync();
		}

		@Override
		public synchronized void write(byte[] buf, int off, int len) throws IOException {
			a.write(buf, off, len);
			b.write(buf, off, len);
			for (int i = off; i < off + len; i++) if (buf[i] == '\n') { sync(); break; }
		}

		@Override
		public synchronized void flush() throws IOException {
			a.flush();
			b.flush();
		}

		private void sync() {
			try {
				b.getFD().sync();
			} catch (IOException ignored) {
				// best effort
			}
		}
	}
}
