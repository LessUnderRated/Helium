package net.fabricmc.loader.impl.game.minecraft;

import java.io.File;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.impl.FabricLoaderImpl;

/**
 * Called from Minecraft classes that Fabric Loader patched at bake time (EntrypointPatch,
 * BrandingPatch). Fabric's patches stay in the baked game jar; this class answers them.
 */
public final class Hooks {
	public static final String INTERNAL_NAME = Hooks.class.getName().replace('.', '/');

	public static String appletMainClass;

	public static final String FABRIC = "fabric";
	public static final String VANILLA = "vanilla";

	private Hooks() { }

	public static String insertBranding(final String brand) {
		String ours = FabricLoaderImpl.INSTANCE.getManifest().branding;
		if (ours == null || ours.isEmpty()) return brand;
		if (brand == null || brand.isEmpty()) return ours;
		return VANILLA.equals(brand) ? ours : brand + ',' + ours;
	}

	public static void startClient(File runDir, Object gameInstance) {
		if (runDir == null) runDir = new File(".");

		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		loader.prepareModInit(runDir.toPath(), gameInstance);
		long t = System.nanoTime();
		loader.invokeEntrypoints("main", ModInitializer.class, ModInitializer::onInitialize);
		loader.invokeEntrypoints("client", ClientModInitializer.class, ClientModInitializer::onInitializeClient);
		dev.helium.runtime.Log.info("mod initialization took %.0f ms", (System.nanoTime() - t) / 1e6);
	}

	public static void startServer(File runDir, Object gameInstance) {
		if (runDir == null) runDir = new File(".");

		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		loader.prepareModInit(runDir.toPath(), gameInstance);
		loader.invokeEntrypoints("main", ModInitializer.class, ModInitializer::onInitialize);
		loader.invokeEntrypoints("server", DedicatedServerModInitializer.class, DedicatedServerModInitializer::onInitializeServer);
	}

	public static void setGameInstance(Object gameInstance) {
		FabricLoaderImpl.INSTANCE.setGameInstance(gameInstance);
	}
}
