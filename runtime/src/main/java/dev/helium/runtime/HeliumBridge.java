package dev.helium.runtime;

import java.nio.file.Path;
import java.util.List;

import net.fabricmc.loader.api.MappingResolver;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.ObjectShare;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

/** Lets FabricLoaderImpl (in Fabric's package) build package-private Helium objects. */
public final class HeliumBridge {
	private HeliumBridge() { }

	public static ObjectShare newObjectShare() { return new HeliumObjectShare(); }
	public static MappingResolver newMappingResolver(String runtime, List<String> ns) { return new HeliumMappingResolver(runtime, ns); }
	public static HeliumModContainer newModContainer(BakeManifest.Mod m, Path jar) { return new HeliumModContainer(m, jar); }
	public static BakeManifest.Mod spec(HeliumModContainer c) { return c.spec(); }

	public static <T> EntrypointContainer<T> newEntrypointContainer(T instance, ModContainer provider, String definition) {
		return new HeliumEntrypointContainer<>(instance, provider, definition);
	}
}
