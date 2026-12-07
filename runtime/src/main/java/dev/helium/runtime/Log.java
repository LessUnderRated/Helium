package dev.helium.runtime;

/** Tiny logger: Minecraft redirects System.out into its own log, so this stays dependency-free. */
public final class Log {
	private static final boolean DEBUG = Boolean.getBoolean("helium.debug");

	private Log() { }

	public static void info(String msg, Object... args) {
		System.out.println("[Helium] " + format(msg, args));
	}

	public static void warn(String msg, Object... args) {
		System.out.println("[Helium/WARN] " + format(msg, args));
	}

	public static void debug(String msg, Object... args) {
		if (DEBUG) System.out.println("[Helium/DEBUG] " + format(msg, args));
	}

	private static String format(String msg, Object... args) {
		return args.length == 0 ? msg : String.format(msg, args);
	}
}
