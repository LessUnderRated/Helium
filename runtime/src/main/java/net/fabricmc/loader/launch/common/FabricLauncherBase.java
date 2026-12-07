package net.fabricmc.loader.launch.common;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collection;
import java.util.Collections;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.FabricLoaderImpl;

import dev.helium.runtime.Log;

/**
 * Helium's version of Fabric Loader's old launcher facade. There is no class loader of Helium's
 * own: the game runs on the JVM's class path, and every class is already in its final, baked form.
 */
@Deprecated
public class FabricLauncherBase implements FabricLauncher {
	private static final FabricLauncherBase INSTANCE = new FabricLauncherBase();

	public FabricLauncherBase() { }

	public static Class<?> getClass(String className) throws ClassNotFoundException {
		return Class.forName(className, true, INSTANCE.getTargetClassLoader());
	}

	public static FabricLauncher getLauncher() {
		return INSTANCE;
	}

	@Override
	public void propose(URL url) {
		Log.warn("a mod asked to add %s to the class path at runtime; Helium cannot do that (bake it in instead)", url);
	}

	@Override
	public EnvType getEnvironmentType() {
		return FabricLoaderImpl.INSTANCE.getEnvironmentType();
	}

	@Override
	public boolean isClassLoaded(String name) {
		return false; // not observable on the app class loader; nothing is transformed under Helium anyway
	}

	@Override
	public InputStream getResourceAsStream(String name) {
		return getTargetClassLoader().getResourceAsStream(name);
	}

	@Override
	public ClassLoader getTargetClassLoader() {
		return FabricLauncherBase.class.getClassLoader();
	}

	@Override
	public byte[] getClassByteArray(String name, boolean runTransformers) throws IOException {
		try (InputStream in = getResourceAsStream(name.replace('.', '/') + ".class")) {
			if (in == null) return null;
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
			return out.toByteArray(); // already final: the bake ran all transformers
		}
	}

	@Override
	public boolean isDevelopment() {
		return false;
	}

	@Override
	public Collection<URL> getLoadTimeDependencies() {
		return Collections.emptyList();
	}
}
