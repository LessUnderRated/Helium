package dev.helium.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Paths;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.FabricLoaderImpl;

/**
 * Main class of a baked Helium version. Replaces Fabric's KnotClient: no class loader,
 * no transformer, no mod discovery. It records the launch arguments, runs the
 * {@code preLaunch} entrypoints and hands over to Minecraft's own main method.
 */
public final class HeliumMain {
	private HeliumMain() { }

	/** Fabric Loader's jar earlier on the class path would shadow Helium's FabricLoaderImpl. */
	private static void checkNoFabricLoader() {
		java.net.URL own = HeliumMain.class.getProtectionDomain().getCodeSource() != null ? HeliumMain.class.getProtectionDomain().getCodeSource().getLocation() : null;
		java.security.CodeSource cs = FabricLoaderImpl.class.getProtectionDomain().getCodeSource();
		java.net.URL impl = cs != null ? cs.getLocation() : null;

		if (own != null && impl != null && !own.equals(impl)) {
			throw new IllegalStateException("[Helium] Fabric Loader is on the class path (" + impl + "), so Helium's runtime is shadowed. "
					+ "This version JSON still lists Fabric's libraries: re-bake with helium-baker 0.1.3 or newer, or remove the net.fabricmc / org.ow2.asm libraries from it.");
		}
	}

	/**
	 * Under Fabric, Mixin instantiates each config's plugin and calls onLoad() before any
	 * entrypoint runs. Some mods keep state there (ModernFix reads its config in onLoad), so the
	 * same is done here. The plugin's other callbacks (shouldApplyMixin, pre/postApply) already
	 * ran at bake time and their effect is in the baked classes.
	 */
	private static void replayMixinPlugins(FabricLoaderImpl loader) {
		java.util.Set<String> failed = new java.util.LinkedHashSet<>();
		for (BakeManifest.MixinPlugin p : loader.getManifest().mixinPlugins) {
			if (p.className.startsWith("com.chocohead.mm.")) continue; // handled by compat.ManninghamMills
			try {
				Class<?> c = Class.forName(p.className, true, HeliumMain.class.getClassLoader());
				java.lang.reflect.Constructor<?> ctor = c.getDeclaredConstructor();
				ctor.setAccessible(true);
				Object plugin = ctor.newInstance();
				java.lang.reflect.Method onLoad = c.getMethod("onLoad", String.class);
				onLoad.invoke(plugin, p.mixinPackage);
			} catch (Throwable t) {
				// Typically the plugin asks Mixin's own services for something (a logger); without Mixin
				// that fails the same way later if the mod touches it, so this is informational only.
				Throwable c = t instanceof java.lang.reflect.InvocationTargetException ? t.getCause() : t;
				failed.add(p.mod + " (" + c.getClass().getSimpleName() + ")");
			}
		}

		if (!failed.isEmpty()) Log.info("Mixin plugins that need Mixin itself were skipped: %s", String.join(", ", failed));
	}

	public static void main(String[] args) throws Throwable {
		long t0 = System.nanoTime();
		checkNoFabricLoader();
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		loader.setLaunchArguments(args);

		for (int i = 0; i < args.length - 1; i++) {
			if (args[i].equals("--gameDir")) loader.setGameDir(Paths.get(args[i + 1]));
		}

		if (!Boolean.getBoolean("helium.noMixinPlugins")) replayMixinPlugins(loader);
		dev.helium.runtime.compat.ManninghamMills.restore(loader);
		loader.invokeEntrypoints("preLaunch", PreLaunchEntrypoint.class, PreLaunchEntrypoint::onPreLaunch);
		Log.info("pre-launch done in %.0f ms; starting %s", (System.nanoTime() - t0) / 1e6, loader.getManifest().gameMain);

		Class<?> main = Class.forName(loader.getManifest().gameMain, true, HeliumMain.class.getClassLoader());
		MethodHandle mh = MethodHandles.publicLookup().findStatic(main, "main", MethodType.methodType(void.class, String[].class));
		mh.invokeExact(args);
	}
}
