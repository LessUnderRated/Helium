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

	public static void main(String[] args) throws Throwable {
		long t0 = System.nanoTime();
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		loader.setLaunchArguments(args);

		for (int i = 0; i < args.length - 1; i++) {
			if (args[i].equals("--gameDir")) loader.setGameDir(Paths.get(args[i + 1]));
		}

		loader.invokeEntrypoints("preLaunch", PreLaunchEntrypoint.class, PreLaunchEntrypoint::onPreLaunch);
		Log.info("pre-launch done in %.0f ms; starting %s", (System.nanoTime() - t0) / 1e6, loader.getManifest().gameMain);

		Class<?> main = Class.forName(loader.getManifest().gameMain, true, HeliumMain.class.getClassLoader());
		MethodHandle mh = MethodHandles.publicLookup().findStatic(main, "main", MethodType.methodType(void.class, String[].class));
		mh.invokeExact(args);
	}
}
