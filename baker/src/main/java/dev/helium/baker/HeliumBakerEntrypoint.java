package dev.helium.baker;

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

		int code;

		try {
			code = new Baker(BakeSettings.fromSystemProperties()).run() ? 0 : 1;
		} catch (Throwable t) {
			System.err.println("[Helium] bake FAILED");
			t.printStackTrace();
			code = 2;
		}

		if (Boolean.getBoolean("helium.bake.continue")) {
			System.out.println("[Helium] helium.bake.continue=true: continuing into normal Fabric launch");
			return;
		}

		System.out.flush();
		System.err.flush();
		System.exit(code);
	}
}
