package net.fabricmc.loader.launch.common;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collection;

import net.fabricmc.api.EnvType;

/**
 * Fabric Loader's old (pre-0.12) launcher interface, still shipped by Fabric Loader for mods
 * that use it (Cardinal Components 4.x, ...). Same signatures as Fabric's.
 */
@Deprecated
public interface FabricLauncher {
	void propose(URL url);

	EnvType getEnvironmentType();

	boolean isClassLoaded(String name);

	InputStream getResourceAsStream(String name);

	ClassLoader getTargetClassLoader();

	byte[] getClassByteArray(String name, boolean runTransformers) throws IOException;

	boolean isDevelopment();

	Collection<URL> getLoadTimeDependencies();
}
