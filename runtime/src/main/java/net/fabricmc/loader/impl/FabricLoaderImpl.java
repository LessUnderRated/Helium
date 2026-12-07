package net.fabricmc.loader.impl;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import com.google.gson.Gson;

import dev.helium.runtime.BakeManifest;
import dev.helium.runtime.HeliumBridge;
import dev.helium.runtime.HeliumModContainer;
import dev.helium.runtime.Log;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.EntrypointException;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.LanguageAdapterException;
import net.fabricmc.loader.api.MappingResolver;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.ObjectShare;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

/**
 * Helium's implementation of the Fabric Loader API.
 *
 * <p>Same class name as Fabric's so that {@code FabricLoader.getInstance()} and mods that
 * (unwisely) touch {@code FabricLoaderImpl.INSTANCE} keep working. Unlike Fabric, nothing is
 * discovered, resolved, remapped or transformed here: the mod set was resolved by real Fabric
 * Loader at bake time and is read back from a small JSON manifest.</p>
 */
public final class FabricLoaderImpl implements FabricLoader {
	public static final String VERSION = "0.20.1+helium";
	public static final String MOD_ID = "fabricloader";
	public static final FabricLoaderImpl INSTANCE = new FabricLoaderImpl();

	private final BakeManifest manifest;
	private final Map<String, HeliumModContainer> modMap = new LinkedHashMap<>();
	private final List<ModContainer> mods = new ArrayList<>();
	private final Map<String, LanguageAdapter> adapters = new HashMap<>();
	private final Map<String, Object> entrypointInstances = new HashMap<>();
	private final ObjectShare objectShare = HeliumBridge.newObjectShare();
	private final MappingResolver mappingResolver;

	private Path gameDir = Paths.get(".").toAbsolutePath().normalize();
	private Path configDir;
	private Object gameInstance;
	private String[] launchArgs = new String[0];

	private FabricLoaderImpl() {
		long start = System.nanoTime();
		this.manifest = readManifest();
		this.mappingResolver = HeliumBridge.newMappingResolver(manifest.runtimeNamespace, manifest.namespaces);
		Map<String, Path> classpath = indexClassPath();
		Path librariesDir = findLibrariesDir();

		for (BakeManifest.Mod m : manifest.mods) {
			Path jar = null;

			if (m.file != null) {
				jar = classpath.get(m.file);
				if (jar == null && librariesDir != null && m.libraryPath != null) {
					Path p = librariesDir.resolve(m.libraryPath);
					if (Files.exists(p)) jar = p;
				}
				if (jar == null) Log.warn("jar %s of mod %s is not on the class path; its resources will be missing", m.file, m.id);
			} else if ("java".equals(m.id)) {
				jar = Paths.get(System.getProperty("java.home"));
			}

			HeliumModContainer c = HeliumBridge.newModContainer(m, jar);
			modMap.put(m.id, c);
			for (String alias : m.provides) modMap.putIfAbsent(alias, c);
			mods.add(c);
		}

		for (Map.Entry<String, String> e : manifest.languageAdapters.entrySet()) {
			adapters.put(e.getKey(), null); // created lazily
		}

		Log.info("Helium runtime ready: %d mods for Minecraft %s, baked with Fabric Loader %s (%.1f ms)",
				mods.size(), manifest.gameVersion, manifest.fabricLoaderVersion, (System.nanoTime() - start) / 1e6);
	}

	private static BakeManifest readManifest() {
		try (InputStream in = FabricLoaderImpl.class.getClassLoader().getResourceAsStream("helium/manifest.json")) {
			if (in == null) throw new IllegalStateException("helium/manifest.json missing: this is not a baked Helium runtime jar");

			try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
				return new Gson().fromJson(r, BakeManifest.class);
			}
		} catch (IOException e) {
			throw new RuntimeException("Helium: failed to read manifest", e);
		}
	}

	private static Map<String, Path> indexClassPath() {
		Map<String, Path> ret = new HashMap<>();

		for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
			if (entry.isEmpty()) continue;
			Path p = Paths.get(entry);
			Path name = p.getFileName();
			if (name != null) ret.putIfAbsent(name.toString(), p.toAbsolutePath());
		}

		return ret;
	}

	/** libraries/dev/helium/baked/runtime/<v>/runtime-<v>.jar -> libraries/ */
	private static Path findLibrariesDir() {
		try {
			Path self = Paths.get(FabricLoaderImpl.class.getProtectionDomain().getCodeSource().getLocation().toURI());

			for (Path p = self.getParent(); p != null; p = p.getParent()) {
				if (p.getFileName() != null && p.getFileName().toString().equals("libraries")) return p;
			}
		} catch (URISyntaxException | RuntimeException e) {
			Log.debug("can't locate libraries dir: %s", e);
		}

		return null;
	}

	// ---- Helium internals ------------------------------------------------------------------

	public BakeManifest getManifest() {
		return manifest;
	}

	public void setLaunchArguments(String[] args) {
		this.launchArgs = args.clone();
	}

	public void setGameDir(Path dir) {
		this.gameDir = dir.toAbsolutePath().normalize();
		this.configDir = null;
	}

	public void prepareModInit(Path runDir, Object gameInstance) {
		setGameDir(runDir);
		this.gameInstance = gameInstance;
	}

	public void setGameInstance(Object gameInstance) {
		this.gameInstance = gameInstance;
	}

	// ---- FabricLoader API ------------------------------------------------------------------

	@Override
	public <T> List<T> getEntrypoints(String key, Class<T> type) {
		List<EntrypointContainer<T>> containers = getEntrypointContainers(key, type);
		List<T> ret = new ArrayList<>(containers.size());
		for (EntrypointContainer<T> c : containers) ret.add(c.getEntrypoint());
		return ret;
	}

	@Override
	public <T> List<EntrypointContainer<T>> getEntrypointContainers(String key, Class<T> type) {
		List<EntrypointContainer<T>> ret = new ArrayList<>();
		EntrypointException error = null;

		for (ModContainer mc : mods) {
			HeliumModContainer mod = (HeliumModContainer) mc;
			List<BakeManifest.Entrypoint> eps = HeliumBridge.spec(mod).entrypoints.get(key);
			if (eps == null) continue;

			for (BakeManifest.Entrypoint ep : eps) {
				try {
					T instance = createEntrypoint(mod, ep, type);
					ret.add(HeliumBridge.newEntrypointContainer(instance, mod, ep.value));
				} catch (Throwable t) {
					EntrypointException ex = new EntrypointException(key, mod.getMetadata().getId(), t);
					if (error == null) error = ex; else error.addSuppressed(ex);
				}
			}
		}

		if (error != null) throw error;
		return ret;
	}

	private synchronized <T> T createEntrypoint(ModContainer mod, BakeManifest.Entrypoint ep, Class<T> type) throws LanguageAdapterException {
		String cacheKey = ep.adapter + '\0' + ep.value + '\0' + type.getName();
		Object cached = entrypointInstances.get(cacheKey);
		if (cached != null) return type.cast(cached);

		T instance = adapter(ep.adapter).create(mod, ep.value, type);
		entrypointInstances.put(cacheKey, instance);
		return instance;
	}

	private LanguageAdapter adapter(String name) throws LanguageAdapterException {
		if (name == null || "default".equals(name)) return LanguageAdapter.getDefault();
		LanguageAdapter a = adapters.get(name);
		if (a != null) return a;

		String cls = manifest.languageAdapters.get(name);
		if (cls == null) throw new LanguageAdapterException("unknown language adapter " + name);

		try {
			a = (LanguageAdapter) Class.forName(cls, true, FabricLoaderImpl.class.getClassLoader()).getDeclaredConstructor().newInstance();
		} catch (ReflectiveOperationException | ClassCastException e) {
			throw new LanguageAdapterException("can't create language adapter " + cls, e);
		}

		adapters.put(name, a);
		return a;
	}

	@Override
	public <T> void invokeEntrypoints(String key, Class<T> type, Consumer<? super T> invoker) {
		RuntimeException error = null;
		List<EntrypointContainer<T>> list;

		try {
			list = getEntrypointContainers(key, type);
		} catch (EntrypointException e) {
			throw e;
		}

		for (EntrypointContainer<T> c : list) {
			try {
				invoker.accept(c.getEntrypoint());
			} catch (Throwable t) {
				RuntimeException ex = new RuntimeException(String.format("Could not execute entrypoint stage '%s' due to errors, provided by '%s' at '%s'!",
						key, c.getProvider().getMetadata().getId(), c.getDefinition()), t);
				if (error == null) error = ex; else error.addSuppressed(ex);
			}
		}

		if (error != null) throw error;
	}

	@Override public ObjectShare getObjectShare() { return objectShare; }
	@Override public MappingResolver getMappingResolver() { return mappingResolver; }
	@Override public Optional<ModContainer> getModContainer(String id) { return Optional.ofNullable(modMap.get(id)); }
	@Override public Collection<ModContainer> getAllMods() { return Collections.unmodifiableList(mods); }
	@Override public boolean isModLoaded(String id) { return modMap.containsKey(id); }
	@Override public boolean isDevelopmentEnvironment() { return false; }
	@Override public EnvType getEnvironmentType() { return EnvType.valueOf(manifest.envType); }
	@Override public String getRawGameVersion() { return manifest.gameVersion; }

	@Override
	public Object getGameInstance() {
		return gameInstance;
	}

	@Override public Path getGameDir() { return gameDir; }
	@Override @Deprecated public File getGameDirectory() { return gameDir.toFile(); }

	@Override
	public Path getConfigDir() {
		Path c = configDir;

		if (c == null) {
			c = gameDir.resolve("config");

			try {
				Files.createDirectories(c);
			} catch (IOException e) {
				throw new RuntimeException("Helium: can't create config dir " + c, e);
			}

			configDir = c;
		}

		return c;
	}

	@Override @Deprecated public File getConfigDirectory() { return getConfigDir().toFile(); }

	@Override
	public String[] getLaunchArguments(boolean sanitize) {
		if (!sanitize) return launchArgs.clone();
		List<String> out = new ArrayList<>();

		for (int i = 0; i < launchArgs.length; i++) {
			String a = launchArgs[i];

			if (a.equals("--accessToken") || a.equals("--session") || a.equals("--uuid") || a.equals("--clientId") || a.equals("--xuid")) {
				i++; // skip value
				continue;
			}

			out.add(a);
		}

		return out.toArray(new String[0]);
	}
}
