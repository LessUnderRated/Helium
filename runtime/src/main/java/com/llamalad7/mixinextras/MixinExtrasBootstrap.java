package com.llamalad7.mixinextras;

import net.fabricmc.loader.impl.FabricLoaderImpl;

/**
 * Helium stand-in for MixinExtras' bootstrap. Mods call {@code init()} from their pre-launch or
 * Mixin plugin code so that MixinExtras' injectors are registered with Mixin. Under Helium those
 * injectors already ran at bake time and Mixin is not present, so there is nothing to do.
 */
public final class MixinExtrasBootstrap {
	private MixinExtrasBootstrap() { }

	public static String getVersion() {
		String v = FabricLoaderImpl.INSTANCE.getManifest().mixinExtrasVersion;
		return v != null ? v : "0.5.0";
	}

	public static void init() {
		// already applied at bake time
	}
}
