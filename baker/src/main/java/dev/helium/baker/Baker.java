package dev.helium.baker;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.Person;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.fabricmc.loader.impl.launch.FabricLauncher;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;

/**
 * Ahead-of-time conversion of a running Fabric instance into a Helium version.
 *
 * <p>Fabric normally does all of this lazily, on the device, every launch: remap the game,
 * parse every mod, build Mixin's model of every target, then rewrite each class as it loads
 * through its own class loader. The baker asks Fabric for the final bytes of every class once,
 * writes them to plain jars, and records the resolved mod set in a manifest. Playing then needs
 * only the JVM's own class loader and a ~100 KB runtime.</p>
 */
final class Baker {
	static final String VERSION = Optional.ofNullable(Baker.class.getPackage().getImplementationVersion()).orElse("0.1.5");
	private static final String GROUP_PATH = "dev/helium/baked";
	private static final String GROUP = "dev.helium.baked";
	private static final String[] SUPPORT_PREFIXES = { "org/spongepowered/", "com/llamalad7/mixinextras/", "org/objectweb/asm/" };
	private static final String MAIN_CLASS = "dev.helium.runtime.HeliumMain";
	private static final String BAKER_ID = "helium-baker";

	private final BakeSettings settings;
	private final Report report = new Report();
	private final Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

	private FabricLauncher launcher;
	private IMixinTransformer transformer;

	/** classes present in some baked output jar */
	private final Set<String> provided = new HashSet<>(1 << 15);
	/** referenced classes / loader-API members, by source label (only classes that can actually load) */
	private final Map<String, Set<String>> refsBySource = new LinkedHashMap<>();
	private final Map<String, Set<String>> memberRefsBySource = new LinkedHashMap<>();
	private final Map<String, Set<String>> eagerLoaderRefsBySource = new LinkedHashMap<>();

	private Path librariesDir;
	private String hash;
	private String artifactPrefix;
	/** Helium jars that go on the class path after the vanilla libraries (runtime, mods). */
	private final List<String> libraryCoords = new ArrayList<>();
	/** vanilla libraries some Mixin patched: original jar -> coordinates of the patched copy */
	private final Map<Path, String> patchedLibraries = new LinkedHashMap<>();
	private final Set<String> writtenArtifacts = new HashSet<>();

	Baker(BakeSettings settings) {
		this.settings = settings;
	}

	boolean run() throws Exception {
		long t0 = System.nanoTime();
		FabricLoader fl = FabricLoader.getInstance();
		launcher = FabricLauncherBase.getLauncher();
		transformer = (IMixinTransformer) MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
		if (transformer == null) throw new IllegalStateException("Mixin transformer is not active; is this a Knot launch?");


		// ---- locate inputs ------------------------------------------------------------------
		ModContainer minecraft = fl.getModContainer("minecraft").orElseThrow(() -> new IllegalStateException("no minecraft mod"));
		List<Path> gameJars = codeSourcePaths(minecraft);
		@SuppressWarnings("unchecked")
		List<Path> inputGameJars = (List<Path>) fl.getObjectShare().get("fabric-loader:inputGameJars");
		Path inputGameJar = inputGameJars != null && !inputGameJars.isEmpty() ? inputGameJars.get(0) : gameJars.get(0);
		String vanillaId = vanillaVersionId(inputGameJar, fl.getRawGameVersion());
		Path root = settings.root != null ? settings.root : findLauncherRoot(inputGameJar);
		if (root == null) root = fl.getGameDir().resolve("helium-out");
		String outId = settings.versionId != null ? settings.versionId : fl.getRawGameVersion() + "-helium";
		librariesDir = root.resolve("libraries");
		artifactPrefix = "helium-" + sanitize(outId) + "-";

		System.out.println("[Helium] baking " + fl.getAllMods().size() + " mods for " + vanillaId + " into version '" + outId + "' under " + root);

		List<ModPlan> plans = new ArrayList<>();
		Set<Path> claimed = new HashSet<>(gameJars);

		for (ModContainer c : fl.getAllMods()) {
			ModPlan p = new ModPlan(c);
			String parent = c.getContainingMod().map(m -> m.getMetadata().getId()).orElse(null);
			p.parent = parent;

			if (BAKER_ID.equals(p.id)) {
				claimed.addAll(codeSourcePaths(c)); // the baker never ships
				continue;
			} else if ("builtin".equals(c.getMetadata().getType()) || "fabricloader".equals(p.id)) {
				p.virtual = true; // Helium's runtime jar stands in for Fabric Loader
				if ("fabricloader".equals(p.id)) claimed.addAll(codeSourcePaths(c));
			} else if ("fabricloader".equals(parent)) {
				p.virtual = true; // e.g. mixinextras: only its runtime support classes are needed, via tree-shaking
				claimed.addAll(codeSourcePaths(c));
			} else {
				p.sources = codeSourcePaths(c);
				claimed.addAll(p.sources);
			}

			plans.add(p);
		}

		Set<Path> knotSources = knotCodeSources();
		List<Path> libraries = new ArrayList<>();
		for (Path p : knotSources) if (!claimed.contains(p)) libraries.add(p);
		libraries.sort(Comparator.comparing(Path::toString));

		hash = fingerprint(outId, gameJars, plans, libraries);
		Path versionDir = root.resolve("versions").resolve(outId);
		Path parentJson = root.resolve("versions").resolve(vanillaId).resolve(vanillaId + ".json");
		JsonObject parent = Files.exists(parentJson) ? gson.fromJson(new String(Files.readAllBytes(parentJson), StandardCharsets.UTF_8), JsonObject.class) : null;
		Path versionJson = versionDir.resolve(outId + ".json");

		if (!Boolean.getBoolean("helium.force") && upToDate(versionJson)) {
			System.out.println("[Helium] '" + outId + "' is already baked from exactly these inputs (" + hash + "); nothing to do. Use -Dhelium.force=true to rebake.");
			return true;
		}

		// ---- bake ---------------------------------------------------------------------------
		List<Path> gameOutputs = new ArrayList<>();

		for (int i = 0; i < gameJars.size(); i++) {
			// flattened version: the baked game jar IS the version jar, vanilla's jar is never on the class path
			Path explicit = parent != null && i == 0 ? versionDir.resolve(outId + ".jar") : null;
			BakeResult r = bakeSource(gameJars.get(i), "minecraft" + (i == 0 ? "" : "-" + i), "minecraft", true, explicit);
			gameOutputs.add(r.out);
		}

		for (ModPlan p : plans) {
			if (p.virtual) continue;

			for (int i = 0; i < p.sources.size(); i++) {
				BakeResult r = bakeSource(p.sources.get(i), "mod-" + sanitize(p.id) + (i == 0 ? "" : "-" + i), p.id, true, null);
				if (i == 0) p.out = r.out;
			}
		}

		for (Path lib : libraries) {
			String label = "lib:" + lib.getFileName();
			BakeResult r = bakeSource(lib, "lib-" + sanitize(stripJar(lib.getFileName().toString())), label, false, null);

			if (r.out != null) {
				String coords = libraryCoords.remove(libraryCoords.size() - 1);
				patchedLibraries.put(lib.toAbsolutePath().normalize(), coords);
				report.add(Report.Level.INFO, label, "Mixins changed " + r.changed + " classes; the patched copy replaces the vanilla library in the version");
				if (parent == null) report.add(Report.Level.WARN, label, "vanilla version JSON not found, so the patched copy can only be appended after the vanilla library (which then wins on most launchers)");
			}
		}

		// ---- runtime jar: Helium runtime + tree-shaken Mixin support classes + manifest ----
		Map<String, byte[]> support = collectSupportClasses();
		JsonObject manifest = buildManifest(fl, vanillaId, plans, gameOutputs);
		Path runtimeJar = writeRuntimeJar(support, manifest);
		checkLoaderApi(runtimeJar);

		// ---- version ------------------------------------------------------------------------
		if (parent != null) {
			writeFlatVersionJson(versionJson, outId, vanillaId, parent, root, fl);
		} else {
			report.add(Report.Level.WARN, "setup", "no " + parentJson + "; wrote an inheritsFrom version instead (patched libraries and JVM args may not take effect)");
			for (String c : patchedLibraries.values()) libraryCoords.add(c);
			writeVersionJson(versionJson, outId, vanillaId, fl);
		}
		cleanupOldBakes();
		writeLogConfig(versionDir);
		if (settings.copyConfig) copyConfig(fl.getGameDir(), root, outId);

		double secs = (System.nanoTime() - t0) / 1e9;
		report.summary.put("Helium", VERSION);
		report.summary.put("Fabric Loader", fabricLoaderVersion(fl));
		report.summary.put("Minecraft", vanillaId + " (runtime namespace " + fl.getMappingResolver().getCurrentRuntimeNamespace() + ")");
		report.summary.put("Output version", outId);
		report.summary.put("Launcher root", root.toString());
		report.summary.put("Bake id", hash);
		report.summary.put("Mods", String.valueOf(plans.size()));
		report.summary.put("Mixin support classes", support.size() + " (copied into the runtime jar)");
		report.summary.put("Time", String.format(Locale.ROOT, "%.1f s", secs));
		report.summary.put("Result", report.count(Report.Level.ERROR) == 0 ? "OK" : report.count(Report.Level.ERROR) + " error(s), see below");

		Path reportFile = versionDir.resolve("helium-bake-report.txt");
		report.write(reportFile);
		report.write(fl.getGameDir().resolve("helium").resolve("bake-report.txt"));

		System.out.println("[Helium] ====================================================");
		System.out.println("[Helium] Baked '" + outId + "' in " + String.format(Locale.ROOT, "%.1f", secs) + " s: "
				+ report.count(Report.Level.ERROR) + " errors, " + report.count(Report.Level.WARN) + " warnings.");
		System.out.println("[Helium] Report: " + reportFile);
		System.out.println("[Helium] Select version '" + outId + "' in your launcher to play without a mod loader.");
		System.out.println("[Helium] ====================================================");
		return report.count(Report.Level.ERROR) == 0;
	}

	// ======================================================================================
	// baking one code source

	static final class ModPlan {
		final ModContainer container;
		final String id;
		String parent;
		boolean virtual;
		List<Path> sources = Collections.emptyList();
		Path out;

		ModPlan(ModContainer c) {
			this.container = c;
			this.id = c.getMetadata().getId();
		}
	}

	static final class BakeResult {
		Path out;
		int classes;
		int changed;
	}

	private BakeResult bakeSource(Path src, String artifactSuffix, String label, boolean alwaysWrite, Path explicitOut) throws IOException {
		long t = System.nanoTime();
		String artifact = artifactPrefix + artifactSuffix;
		Path out = explicitOut != null ? explicitOut : librariesDir.resolve(GROUP_PATH).resolve(artifact).resolve(hash).resolve(artifact + "-" + hash + ".jar");
		Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
		BakeResult r = new BakeResult();
		Set<String> refs = refsBySource.computeIfAbsent(label, k -> new HashSet<>());
		Set<String> members = memberRefsBySource.computeIfAbsent(label, k -> new HashSet<>());
		RefCollector collector = new RefCollector(refs, members);
		collector.eagerLoaderRefs(eagerLoaderRefsBySource.computeIfAbsent(label, k -> new HashSet<>()));
		List<String> localClasses = new ArrayList<>();

		try (Jars.Writer w = new Jars.Writer(tmp, settings.storeUncompressed)) {
			forEachEntry(src, (name, data) -> {
				if (skipEntry(name)) return;

				if (isTransformableClass(name)) {
					String internal = name.substring(0, name.length() - 6);
					localClasses.add(internal);
					r.classes++;

					if (r.classes % 2000 == 0) {
						Runtime rt = Runtime.getRuntime();
						System.out.println(String.format(Locale.ROOT, "[Helium]   ... %s: %d classes (heap %d/%d MB)", label, r.classes,
								(rt.totalMemory() - rt.freeMemory()) / 1048576, rt.maxMemory() / 1048576));
					}

					// Mixin classes go through Mixin too: accessor interfaces are loadable and get rewritten
					// (static accessors call into their target); real mixins are refused and kept as-is.
					byte[] baked = transform(internal.replace('/', '.'), data, label, !alwaysWrite);

					if (baked == null) {
						w.put(name, data); // a mixin: never loaded at runtime, its code now lives in its targets
						return;
					}

					if (!java.util.Arrays.equals(baked, data)) r.changed++;
					w.put(name, baked);

					try {
						collector.scan(baked);
					} catch (RuntimeException e) {
						report.add(Report.Level.INFO, label, "could not scan " + internal + ": " + e);
					}
				} else {
					w.put(name, data);
				}
			});
		}

		if (!alwaysWrite && r.changed == 0) {
			Files.delete(tmp);
			refsBySource.remove(label); // unchanged library: comes from the launcher's own library list
			memberRefsBySource.remove(label);
			eagerLoaderRefsBySource.remove(label);
			return r;
		}

		Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
		provided.addAll(localClasses);
		r.out = out;

		if (explicitOut == null) {
			writtenArtifacts.add(artifact);
			libraryCoords.add(GROUP + ":" + artifact + ":" + hash);
		}
		String line = String.format(Locale.ROOT, "  %-28s %6d classes, %5d transformed  %6.1f s  <- %s", label, r.classes, r.changed, (System.nanoTime() - t) / 1e9, src.getFileName());
		report.sourceLines.add(line);
		System.out.println("[Helium]" + line);
		return r;
	}

	/**
	 * Returns the bytes to ship for a class: Fabric's pre-Mixin patches plus every applied Mixin,
	 * or the original bytes untouched if nothing actually applies (Mixin re-serializes classes it
	 * merely inspected, so a byte comparison would report false changes). null = mixin class.
	 */
	private byte[] transform(String name, byte[] raw, String label, boolean mixinOnly) {
		if (name.startsWith("org.apache.logging.log4j")) return raw; // Knot never transforms log4j either

		byte[] pre;

		try {
			pre = launcher.getClassByteArray(name, true); // Fabric's game patches, class tweakers, @Environment stripping
		} catch (Throwable t) {
			pre = null;
		}

		if (pre == null) pre = raw;
		// For libraries only Mixins count: Fabric's own pre-Mixin patches target the game and mods, and a
		// "difference" there is just the class loader picking a multi-release variant (e.g. LWJGL).
		boolean preChanged = !mixinOnly && !java.util.Arrays.equals(pre, raw);
		byte[] post;

		try {
			post = transformer.transformClassBytes(name, name, pre);
		} catch (Throwable t) {
			if (isIllegalClassLoad(t)) return null;
			report.add(Report.Level.ERROR, label, "Mixin failed on " + name + ": " + rootMessage(t) + " (the class was baked without that mod's changes; under Fabric this would crash when the class loads)");
			return pre;
		}

		// MixinTransformer returns the very same array when no mixin or coprocessor touched the class.
		if (post != null && post != pre) return post;
		return preChanged ? pre : raw;
	}

	private static boolean isTransformableClass(String name) {
		return name.endsWith(".class") && !name.startsWith("META-INF/") && !name.endsWith("module-info.class") && !name.endsWith("package-info.class");
	}

	private static boolean skipEntry(String name) {
		if (name.endsWith("/")) return true;
		if (name.startsWith("META-INF/jars/")) return true; // nested jars are baked separately
		if (name.startsWith("META-INF/") && name.indexOf('/', 9) < 0) {
			String u = name.toUpperCase(Locale.ROOT);
			return u.endsWith(".SF") || u.endsWith(".RSA") || u.endsWith(".DSA") || u.endsWith(".EC");
		}

		return false;
	}

	interface EntryConsumer {
		void accept(String name, byte[] data) throws IOException;
	}

	private static void forEachEntry(Path src, EntryConsumer c) throws IOException {
		if (Files.isDirectory(src)) {
			List<Path> files;

			try (Stream<Path> s = Files.walk(src)) {
				files = s.filter(Files::isRegularFile).sorted().collect(java.util.stream.Collectors.toList());
			}

			for (Path f : files) c.accept(src.relativize(f).toString().replace('\\', '/'), Files.readAllBytes(f));
			return;
		}

		try (ZipFile zip = new ZipFile(src.toFile())) {
			Enumeration<? extends ZipEntry> en = zip.entries();

			while (en.hasMoreElements()) {
				ZipEntry e = en.nextElement();
				if (e.isDirectory()) continue;

				try (InputStream in = zip.getInputStream(e)) {
					c.accept(e.getName(), Jars.readAll(in));
				}
			}
		}
	}

	// ======================================================================================
	// tree-shaken runtime support (CallbackInfo, MixinExtras refs, synthetic Args classes...)

	private Map<String, byte[]> collectSupportClasses() throws IOException {
		Map<String, byte[]> support = new TreeMap<>();
		Map<String, String> firstUser = new LinkedHashMap<>();

		for (Map.Entry<String, Set<String>> e : refsBySource.entrySet()) {
			for (String c : e.getValue()) firstUser.putIfAbsent(c, e.getKey());
		}

		Deque<String> queue = new ArrayDeque<>(firstUser.keySet());
		Set<String> seen = new HashSet<>();
		Set<String> supportRefs = new HashSet<>();
		RefCollector rc = new RefCollector(supportRefs, new HashSet<>());
		ClassLoader cl = Baker.class.getClassLoader();
		ClassLoader sys = ClassLoader.getSystemClassLoader();
		Map<String, byte[]> extrasGenerated = mixinExtrasGeneratedClasses(cl);
		int synthetic = 0;
		provided.add("com/llamalad7/mixinextras/MixinExtrasBootstrap"); // Helium's runtime has a no-op stand-in

		while (!queue.isEmpty()) {
			String c = queue.poll();
			if (!seen.add(c) || provided.contains(c)) continue;
			byte[] b = null;
			boolean supportClass = isSupport(c);

			if (supportClass) {
				try (InputStream in = cl.getResourceAsStream(c + ".class")) {
					if (in != null) b = Jars.readAll(in);
				}
			} else {
				URL u = sys.getResource(c + ".class");
				if (u != null && !isFabricOwned(u.toString())) continue; // JDK or vanilla library
			}

			if (b == null) b = extrasGenerated.get(c.replace('/', '.')); // MixinExtras defined it in memory
			if (b == null) b = generateSynthetic(c); // Mixin: Target$Anonymous$..., Args$..., etc.
			if (b == null && !supportClass && !RefCollector.isLoaderApi(c)) b = fromKnotOnlySource(cl, c);
			if (b != null && !supportClass) synthetic++;

			if (b == null) {
				if (supportClass && firstUser.containsKey(c)) report.add(Report.Level.WARN, firstUser.get(c), "references Mixin/ASM class " + c + " which does not exist");
				continue; // anything else is reported by checkLoaderApi as a missing (usually optional) class
			}

			support.put(c, b);
			supportRefs.clear();
			rc.scan(b);
			for (String r : supportRefs) if (!seen.contains(r) && !provided.contains(r)) queue.add(r);
		}

		report.summary.put("Generated classes", synthetic + " (Mixin/MixinExtras classes that only ever existed in memory)");

		// runtime use of Mixin itself (not just its callback types) cannot work: Mixin is not bootstrapped
		for (Map.Entry<String, Set<String>> e : refsBySource.entrySet()) {
			for (String c : e.getValue()) {
				if (c.equals("org/spongepowered/asm/mixin/Mixins") || c.equals("org/spongepowered/asm/mixin/MixinEnvironment")
						|| c.startsWith("org/spongepowered/asm/launch/") || c.equals("com/llamalad7/mixinextras/MixinExtrasBootstrap")) {
					report.add(Report.Level.WARN, e.getKey(), "calls the Mixin runtime (" + c + "); Mixin is not running under Helium, so this call does nothing useful or fails");
				}
			}
		}

		provided.addAll(support.keySet());
		return support;
	}

	private byte[] generateSynthetic(String internalName) {
		try {
			return transformer.generateClass(MixinEnvironment.getCurrentEnvironment(), internalName.replace('/', '.'));
		} catch (Throwable t) {
			return null;
		}
	}

	/**
	 * A class only Knot can see that is in no baked jar: a mod added a URL to Knot at runtime
	 * (Manningham Mills serves the classes it generates that way). Fabric's own libraries are left
	 * to checkLoaderApi, which reports them.
	 */
	private byte[] fromKnotOnlySource(ClassLoader knot, String c) {
		try {
			URL u = knot.getResource(c + ".class");
			if (u == null || isFabricOwned(u.toString())) return null;
			try (InputStream in = u.openStream()) {
				byte[] b = Jars.readAll(in);
				report.add(Report.Level.INFO, "setup", "captured " + c.replace('/', '.') + " from " + shortUrl(u) + " (not in any jar)");
				return b;
			}
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Classes MixinExtras generated and defined straight into the class loader (e.g. LocalIntRefImpl). */
	@SuppressWarnings("unchecked")
	private static Map<String, byte[]> mixinExtrasGeneratedClasses(ClassLoader cl) {
		try {
			Class<?> utils = Class.forName("com.llamalad7.mixinextras.utils.ClassGenUtils", false, cl);
			return (Map<String, byte[]>) utils.getMethod("getDefinitions").invoke(null);
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			return Collections.emptyMap();
		}
	}

	private static boolean isSupport(String c) {
		for (String p : SUPPORT_PREFIXES) if (c.startsWith(p)) return true;
		return false;
	}

	// ======================================================================================
	// loader-API verification: every call a mod makes into net.fabricmc.loader must exist in Helium

	private void checkLoaderApi(Path runtimeJar) throws IOException {
		RuntimeIndex idx;

		try (InputStream in = Files.newInputStream(runtimeJar)) {
			idx = RuntimeIndex.read(in);
		}

		ClassLoader sys = ClassLoader.getSystemClassLoader();

		for (Map.Entry<String, Set<String>> e : refsBySource.entrySet()) {
			String src = e.getKey();
			Set<String> missingOptional = new java.util.TreeSet<>();
			Set<String> eager = eagerLoaderRefsBySource.getOrDefault(src, java.util.Collections.emptySet());

			for (String c : e.getValue()) {
				if (RefCollector.isLoaderApi(c)) {
					if (!idx.hasClass(c)) {
						if (eager.contains(c)) {
							report.add(Report.Level.ERROR, src, "uses Fabric Loader class " + c.replace('/', '.') + ", which Helium does not provide");
						} else {
							report.add(Report.Level.WARN, src, "uses Fabric Loader class " + c.replace('/', '.') + " only inside lambdas (deferred code, usually behind a check or try/catch); it fails if that code runs");
						}
					}
					continue;
				}

				if (provided.contains(c) || isSupport(c)) continue;
				URL u = sys.getResource(c + ".class");
				if (u != null && !isFabricOwned(u.toString())) continue; // JDK or a vanilla library

				if (u != null) {
					report.add(Report.Level.ERROR, src, "needs " + c.replace('/', '.') + " from Fabric's own libraries (" + shortUrl(u) + "), which are not present under Helium");
				} else {
					missingOptional.add(c.replace('/', '.'));
				}
			}

			for (String m : missingOptional) report.add(Report.Level.INFO, src, "missing class " + m);

			Set<String> members = memberRefsBySource.get(src);
			if (members == null) continue;

			for (String m : members) {
				String owner = m.substring(0, Math.min(idx(m, '.'), idx(m, '#')));
				if (!idx.hasClass(owner)) continue; // already reported as a missing class
				if (!idx.hasMember(m)) {
					report.add(eager.contains(m) ? Report.Level.ERROR : Report.Level.WARN, src, "calls " + m.replace('/', '.') + ", which Helium's loader API does not implement"
							+ (eager.contains(m) ? "" : " (only inside lambdas; fails if that code runs)"));
				}
			}
		}
	}

	private static int idx(String s, char c) {
		int i = s.indexOf(c);
		return i < 0 ? Integer.MAX_VALUE : i;
	}

	private static boolean isFabricOwned(String url) {
		String u = url.replace('\\', '/');
		return u.contains("/net/fabricmc/") || u.contains("/org/ow2/asm/") || u.contains("/io/github/llamalad7/") || u.contains("/.fabric/");
	}

	private static String shortUrl(URL u) {
		String s = u.toString();
		int bang = s.indexOf("!/");
		if (bang > 0) s = s.substring(0, bang);
		return s.substring(s.lastIndexOf('/') + 1);
	}

	// ======================================================================================
	// manifest + runtime jar

	private JsonObject buildManifest(FabricLoader fl, String vanillaId, List<ModPlan> plans, List<Path> gameOutputs) {
		JsonObject m = new JsonObject();
		m.addProperty("format", 1);
		m.addProperty("heliumVersion", VERSION);
		m.addProperty("fabricLoaderVersion", fabricLoaderVersion(fl));
		m.addProperty("gameVersion", fl.getRawGameVersion());
		m.addProperty("gameMain", gameMainClass());
		m.addProperty("envType", fl.getEnvironmentType().name());
		m.addProperty("runtimeNamespace", fl.getMappingResolver().getCurrentRuntimeNamespace());
		JsonArray ns = new JsonArray();
		for (String n : fl.getMappingResolver().getNamespaces()) ns.add(n);
		m.add("namespaces", ns);
		m.addProperty("branding", settings.branding);
		JsonObject adapters = new JsonObject();
		JsonArray mods = new JsonArray();

		for (ModPlan p : plans) {
			ModMetadata md = p.container.getMetadata();
			JsonObject o = new JsonObject();
			o.addProperty("id", md.getId());
			o.addProperty("version", md.getVersion().getFriendlyString());
			o.addProperty("type", md.getType());
			o.addProperty("builtin", "builtin".equals(md.getType()));
			Path out = p.out;

			if ("minecraft".equals(p.id) && !gameOutputs.isEmpty()) out = gameOutputs.get(0);
			if ("fabricloader".equals(p.id)) out = runtimeJarPath();

			if (out != null) {
				o.addProperty("file", out.getFileName().toString());
				if (out.startsWith(librariesDir)) o.addProperty("libraryPath", librariesDir.relativize(out).toString().replace('\\', '/'));
			}

			if (p.parent != null) o.addProperty("parent", p.parent);
			o.addProperty("name", md.getName());
			o.addProperty("description", md.getDescription());
			o.addProperty("environment", md.getEnvironment().name().equals("CLIENT") ? "client" : md.getEnvironment().name().equals("SERVER") ? "server" : "*");
			o.add("provides", strings(md.getProvides()));
			o.add("license", strings(md.getLicense()));
			o.add("authors", people(md.getAuthors()));
			o.add("contributors", people(md.getContributors()));
			o.add("contact", map(md.getContact().asMap()));
			JsonObject icons = new JsonObject();

			for (int size : new int[] { 16, 32, 64, 128, 256, 512 }) {
				md.getIconPath(size).ifPresent(path -> {
					for (Map.Entry<String, JsonElement> e : icons.entrySet()) if (e.getValue().getAsString().equals(path)) return;
					icons.addProperty(String.valueOf(size), path);
				});
			}

			o.add("icons", icons);
			JsonArray deps = new JsonArray();

			for (ModDependency d : md.getDependencies()) {
				JsonObject dj = new JsonObject();
				dj.addProperty("kind", d.getKind().getKey());
				dj.addProperty("modId", d.getModId());
				JsonArray preds = new JsonArray();
				for (VersionPredicate vp : d.getVersionRequirements()) preds.add(vp.toString());
				dj.add("predicates", preds);
				deps.add(dj);
			}

			o.add("dependencies", deps);
			JsonObject custom = new JsonObject();
			for (Map.Entry<String, CustomValue> e : md.getCustomValues().entrySet()) custom.add(e.getKey(), toJson(e.getValue()));
			o.add("custom", custom);
			JsonObject eps = new JsonObject();

			if (!p.virtual && md instanceof LoaderModMetadata) {
				LoaderModMetadata lmd = (LoaderModMetadata) md;

				for (String key : lmd.getEntrypointKeys()) {
					JsonArray arr = new JsonArray();

					for (EntrypointMetadata em : lmd.getEntrypoints(key)) {
						JsonObject ej = new JsonObject();
						ej.addProperty("adapter", em.getAdapter());
						ej.addProperty("value", em.getValue());
						arr.add(ej);
					}

					eps.add(key, arr);
				}

				for (Map.Entry<String, String> a : lmd.getLanguageAdapterDefinitions().entrySet()) adapters.addProperty(a.getKey(), a.getValue());

				if (eps.has("preLaunch")) {
					report.add(Report.Level.INFO, p.id, "has a preLaunch entrypoint; Helium runs it before Minecraft starts, as Fabric does");
				}
			}

			o.add("entrypoints", eps);
			mods.add(o);
		}

		m.add("languageAdapters", adapters);
		m.add("mods", mods);
		m.add("mixinPlugins", mixinPlugins());
		try {
			Class<?> mx = Class.forName("com.llamalad7.mixinextras.MixinExtrasBootstrap", false, Baker.class.getClassLoader());
			m.addProperty("mixinExtrasVersion", (String) mx.getMethod("getVersion").invoke(null));
		} catch (Throwable t) {
			// no MixinExtras in this instance
		}
		return m;
	}

	private String gameMainClass() {
		// The vanilla main class; Fabric's EntrypointPatch already baked the Hooks calls into the game.
		try {
			String cmd = System.getProperty("sun.java.command", "");
			if (cmd.contains("KnotServer")) return "net.minecraft.server.Main";
		} catch (RuntimeException ignored) {
			// fall through
		}

		return "net.minecraft.client.main.Main";
	}

	private Path runtimeJarPath() {
		String artifact = artifactPrefix + "runtime";
		return librariesDir.resolve(GROUP_PATH).resolve(artifact).resolve(hash).resolve(artifact + "-" + hash + ".jar");
	}

	private Path writeRuntimeJar(Map<String, byte[]> support, JsonObject manifest) throws IOException {
		Path out = runtimeJarPath();
		String artifact = artifactPrefix + "runtime";

		try (InputStream template = Baker.class.getClassLoader().getResourceAsStream("helium/helium-runtime.jar")) {
			if (template == null) throw new IllegalStateException("helium-runtime.jar is missing from the baker jar");

			try (Jars.Writer w = new Jars.Writer(out, settings.storeUncompressed); ZipInputStream zin = new ZipInputStream(template)) {
				ZipEntry e;

				while ((e = zin.getNextEntry()) != null) {
					if (!e.isDirectory()) w.put(e.getName(), Jars.readAll(zin));
				}

				for (Map.Entry<String, byte[]> s : support.entrySet()) w.put(s.getKey() + ".class", s.getValue());
				w.put("helium/manifest.json", gson.toJson(manifest).getBytes(StandardCharsets.UTF_8));
			}
		}

		writtenArtifacts.add(artifact);
		libraryCoords.add(GROUP + ":" + artifact + ":" + hash);
		return out;
	}

	// ======================================================================================
	// launcher integration

	private void writeVersionJson(Path file, String outId, String vanillaId, FabricLoader fl) throws IOException {
		JsonObject v = new JsonObject();
		String now = Instant.now().toString();
		v.addProperty("id", outId);
		v.addProperty("inheritsFrom", vanillaId);
		v.addProperty("type", "release");
		v.addProperty("time", now);
		v.addProperty("releaseTime", now);
		v.addProperty("mainClass", MAIN_CLASS);
		JsonArray libs = new JsonArray();

		for (String coords : libraryCoords) {
			JsonObject l = new JsonObject();
			l.addProperty("name", coords);
			libs.add(l);
		}

		v.add("libraries", libs);
		JsonObject args = new JsonObject();
		args.add("game", new JsonArray());
		args.add("jvm", new JsonArray());
		v.add("arguments", args);
		JsonObject h = new JsonObject();
		h.addProperty("bake", hash);
		h.addProperty("baker", VERSION);
		h.addProperty("fabricLoader", fabricLoaderVersion(fl));
		v.add("helium", h);
		Files.createDirectories(file.getParent());
		Files.write(file, gson.toJson(v).getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * A self-contained version (no inheritsFrom): Zalith 2 discards a child's JVM arguments and
	 * appends child libraries after the parent's, which would let unpatched vanilla libraries win.
	 * Flattening gives Helium the class path order it needs on every launcher.
	 */
	private void writeFlatVersionJson(Path file, String outId, String vanillaId, JsonObject parent, Path root, FabricLoader fl) throws IOException {
		JsonObject v = new JsonObject();

		for (Map.Entry<String, JsonElement> e : parent.entrySet()) {
			switch (e.getKey()) {
			case "id": case "mainClass": case "libraries": case "downloads": case "inheritsFrom": case "jar": case "time": case "releaseTime":
				break;
			default:
				v.add(e.getKey(), e.getValue().deepCopy());
			}
		}

		String now = Instant.now().toString();
		v.addProperty("id", outId);
		v.addProperty("clientVersion", fl.getRawGameVersion()); // read by Zalith/HMCL to know the Minecraft version
		stripLoaderArguments(v);

		if (settings.java > 0) {
			// Zalith (auto runtime) and the vanilla launcher pick the bundled Java matching this
			JsonObject jv = new JsonObject();
			jv.addProperty("component", settings.java >= 21 ? "java-runtime-delta" : "java-runtime-gamma");
			jv.addProperty("majorVersion", settings.java);
			v.add("javaVersion", jv);
		}
		v.addProperty("time", now);
		v.addProperty("releaseTime", parent.has("releaseTime") ? parent.get("releaseTime").getAsString() : now);
		v.addProperty("mainClass", MAIN_CLASS);
		JsonArray libs = new JsonArray();
		Set<String> replaced = new HashSet<>();

		for (JsonElement le : parent.getAsJsonArray("libraries")) {
			JsonObject lib = le.getAsJsonObject();

			if (isLoaderLibrary(lib)) {
				// Zalith installs Fabric as one merged JSON (vanilla + loader libraries, no inheritsFrom).
				// Fabric Loader's own FabricLoaderImpl would shadow Helium's, so the loader stack goes.
				report.add(Report.Level.INFO, "setup", "left out Fabric loader library " + lib.get("name").getAsString());
				continue;
			}

			Path local = root.resolve("libraries").resolve(libraryPath(lib)).toAbsolutePath().normalize();
			String patched = patchedLibraries.get(local);

			if (patched != null && replaced.add(patched)) {
				JsonObject nl = new JsonObject();
				nl.addProperty("name", patched);
				if (lib.has("rules")) nl.add("rules", lib.get("rules").deepCopy());
				libs.add(nl);
			} else if (patched == null) {
				libs.add(lib.deepCopy());
			}
		}

		for (Map.Entry<Path, String> e : patchedLibraries.entrySet()) {
			if (!replaced.contains(e.getValue())) {
				JsonObject nl = new JsonObject();
				nl.addProperty("name", e.getValue());
				libs.add(nl);
				report.add(Report.Level.WARN, "setup", "patched library " + e.getKey().getFileName() + " is not in the vanilla library list; appended instead");
			}
		}

		for (String coords : libraryCoords) {
			JsonObject l = new JsonObject();
			l.addProperty("name", coords);
			libs.add(l);
		}

		v.add("libraries", libs);
		addCdsArguments(v, parent);
		JsonObject h = new JsonObject();
		h.addProperty("bake", hash);
		h.addProperty("baker", VERSION);
		h.addProperty("fabricLoader", fabricLoaderVersion(fl));
		h.addProperty("vanilla", vanillaId);
		v.add("helium", h);
		Files.createDirectories(file.getParent());
		Files.write(file, gson.toJson(v).getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Mixin config plugins. Mixin creates them and calls onLoad() at bootstrap, and some mods keep
	 * their configuration there (ModernFix, ...). Helium replays that at startup.
	 */
	private JsonArray mixinPlugins() {
		JsonArray out = new JsonArray();

		try {
			// Mixins.getConfigs() only holds the queue; the processor keeps the configs it selected.
			Object transformer = org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
			Object processor = field(transformer, "processor");
			List<Object> configs = new ArrayList<>();
			for (String f : new String[] {"configs", "pendingConfigs"}) configs.addAll((List<?>) field(processor, f));

			for (Object cfg : configs) {
				Object plugin = call(cfg, "getPlugin");
				if (plugin == null) continue;
				String cls = plugin.getClass().getName();
				if (cls.startsWith("org.spongepowered.") || cls.startsWith("net.fabricmc.loader.") || cls.startsWith("com.llamalad7.mixinextras.")) continue;
				JsonObject o = new JsonObject();
				o.addProperty("config", String.valueOf(call(cfg, "getName")));
				o.addProperty("className", cls);
				o.addProperty("mixinPackage", String.valueOf(call(cfg, "getMixinPackage")));
				java.lang.reflect.Method gd = cfg.getClass().getMethod("getDecoration", String.class);
				gd.setAccessible(true);
				Object mod = gd.invoke(cfg, "fabric-modId");
				if (mod != null) o.addProperty("mod", mod.toString());
				out.add(o);
			}
		} catch (Throwable t) {
			report.add(Report.Level.WARN, "setup", "could not list Mixin config plugins: " + t);
		}

		return out;
	}

	private static Object field(Object o, String name) throws ReflectiveOperationException {
		for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
			try {
				java.lang.reflect.Field f = c.getDeclaredField(name);
				f.setAccessible(true);
				return f.get(o);
			} catch (NoSuchFieldException e) {
				// try the superclass
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static Object call(Object o, String name) throws ReflectiveOperationException {
		java.lang.reflect.Method m = o.getClass().getMethod(name);
		m.setAccessible(true);
		return m.invoke(o);
	}

	private static final String LOG_CONFIG_MARK = "<!-- written by Helium -->";

	/**
	 * Zalith Launcher uses versions/<id>/log4j2.xml and only writes its default when the file is
	 * missing. Helium writes the same configuration plus a filter for one message Zalith's GLFW
	 * emits whenever a frame-limiter wait happens inside an input callback (loading screens,
	 * quitting): about 100 lines while loading and tens of thousands while the game closes.
	 * Only the file Helium wrote itself is ever replaced.
	 */
	private void writeLogConfig(Path versionDir) {
		if (!settings.logFilter) return;
		Path f = versionDir.resolve("log4j2.xml");

		try {
			if (Files.exists(f) && !isReplaceableLogConfig(new String(Files.readAllBytes(f), StandardCharsets.UTF_8))) return;
			String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + LOG_CONFIG_MARK + "\n"
					+ "<Configuration status=\"WARN\">\n"
					+ "    <Appenders>\n"
					+ "        <Console name=\"SysOut\" target=\"SYSTEM_OUT\">\n"
					+ "            <PatternLayout pattern=\"[%d{HH:mm:ss}] [%t/%level]: %msg{nolookups}%n\" />\n"
					+ "        </Console>\n"
					+ "        <RollingRandomAccessFile name=\"File\" fileName=\"logs/latest.log\" filePattern=\"logs/%d{yyyy-MM-dd}-%i.log.gz\">\n"
					+ "            <PatternLayout pattern=\"[%d{HH:mm:ss}] [%t/%level]: %msg{nolookups}%n\" />\n"
					+ "            <Policies>\n"
					+ "                <TimeBasedTriggeringPolicy />\n"
					+ "                <OnStartupTriggeringPolicy />\n"
					+ "            </Policies>\n"
					+ "        </RollingRandomAccessFile>\n"
					+ "    </Appenders>\n"
					+ "    <Loggers>\n"
					+ "        <Root level=\"info\">\n"
					+ "            <filters>\n"
					+ "                <MarkerFilter marker=\"NETWORK_PACKETS\" onMatch=\"DENY\" onMismatch=\"NEUTRAL\" />\n"
					+ "                <!-- Zalith's GLFW: a frame-limiter wait inside an input callback (harmless) -->\n"
					+ "                <RegexFilter regex=\"(?s)\\d+: GLFW event wait requires the event thread outside callbacks.*\" onMatch=\"DENY\" onMismatch=\"NEUTRAL\" />\n"
					+ "                <RegexFilter regex=\"#+ GL ERROR #+\" onMatch=\"DENY\" onMismatch=\"NEUTRAL\" />\n"
					+ "                <RegexFilter regex=\"@ Render\" onMatch=\"DENY\" onMismatch=\"NEUTRAL\" />\n"
					+ "            </filters>\n"
					+ "            <AppenderRef ref=\"SysOut\"/>\n"
					+ "            <AppenderRef ref=\"File\"/>\n"
					+ "        </Root>\n"
					+ "    </Loggers>\n"
					+ "</Configuration>\n";
			Files.write(f, xml.getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			report.add(Report.Level.INFO, "setup", "could not write " + f + ": " + e);
		}
	}

	/** Helium's own file, or Zalith's unmodified default (written on the version's first launch). */
	private static boolean isReplaceableLogConfig(String xml) {
		if (xml.contains(LOG_CONFIG_MARK)) return true;
		String norm = xml.replaceAll("\\s+", "");
		return norm.contains("<MarkerFiltermarker=\"NETWORK_PACKETS\"onMatch=\"DENY\"onMismatch=\"NEUTRAL\"/></filters>")
				&& norm.contains("fileName=\"logs/latest.log\"") && !norm.contains("RegexFilter") && xml.length() < 2000;
	}

	/** Libraries that only Fabric Loader itself needs (loader, Mixin, ASM, mappings, remapper). */
	static boolean isLoaderLibrary(JsonObject lib) {
		if (!lib.has("name")) return false;
		String[] c = lib.get("name").getAsString().split(":");
		if (c.length < 2) return false;
		String g = c[0], a = c[1];
		if (g.equals("org.ow2.asm") || g.equals("io.github.llamalad7")) return true;
		if (g.equals("net.fabricmc")) return true; // fabric-loader, sponge-mixin, intermediary, tiny-*, mapping-io, access-widener
		if (g.equals("org.quiltmc") && (a.startsWith("quilt-loader") || a.contains("mixin"))) return true;
		return false;
	}

	/** Drops JVM/game arguments a merged Fabric JSON carries for the loader (e.g. Zalith's -DFabricMcEmu=). */
	private static void stripLoaderArguments(JsonObject v) {
		if (!v.has("arguments") || !v.get("arguments").isJsonObject()) return;
		JsonObject args = v.getAsJsonObject("arguments");
		for (String kind : new String[] {"jvm", "game"}) {
			if (!args.has(kind) || !args.get(kind).isJsonArray()) continue;
			JsonArray out = new JsonArray();
			for (JsonElement e : args.getAsJsonArray(kind)) {
				if (e.isJsonPrimitive()) {
					String s = e.getAsString();
					if (s.contains("FabricMcEmu") || s.startsWith("-Dfabric.") || s.contains("net.fabricmc")) continue;
				}
				out.add(e);
			}
			args.add(kind, out);
		}
	}

	/**
	 * AppCDS: the JVM maps pre-parsed, pre-verified classes from an archive instead of loading
	 * them from jars. Impossible under Fabric (Knot defines classes itself); Helium's plain class
	 * path makes it work. The archive is recorded during the first launch and reused afterwards.
	 */
	private void addCdsArguments(JsonObject version, JsonObject parent) throws IOException {
		if (!settings.cds) return;
		int java = settings.java > 0 ? settings.java : parent.has("javaVersion") ? parent.getAsJsonObject("javaVersion").get("majorVersion").getAsInt() : 0;

		if (java < 19) {
			report.add(Report.Level.WARN, "setup", "helium.cds needs Java 19+ (this Minecraft version uses Java " + java + "); not enabled");
			return;
		}

		String artifact = artifactPrefix + "cds";
		Files.createDirectories(librariesDir.resolve(GROUP_PATH).resolve(artifact).resolve(hash));
		writtenArtifacts.add(artifact);
		JsonObject args = version.has("arguments") ? version.getAsJsonObject("arguments") : new JsonObject();
		JsonArray jvm = args.has("jvm") ? args.getAsJsonArray("jvm") : new JsonArray();
		jvm.add("-XX:+AutoCreateSharedArchive");
		jvm.add("-Xlog:cds*=off"); // the archive dump lists every class it skips; keep the game log readable
		jvm.add("-XX:SharedArchiveFile=${library_directory}/" + GROUP_PATH + "/" + artifact + "/" + hash + "/helium.jsa");
		args.add("jvm", jvm);
		version.add("arguments", args);
		report.add(Report.Level.INFO, "setup", "AppCDS enabled: the first launch records a class archive (slower once), later launches start faster");
	}

	private static String libraryPath(JsonObject lib) {
		if (lib.has("downloads")) {
			JsonObject d = lib.getAsJsonObject("downloads");

			if (d.has("artifact") && d.getAsJsonObject("artifact").has("path")) {
				return d.getAsJsonObject("artifact").get("path").getAsString();
			}
		}

		String[] p = lib.get("name").getAsString().split(":");
		String file = p[1] + "-" + p[2] + (p.length > 3 ? "-" + p[3] : "") + ".jar";
		return p[0].replace('.', '/') + "/" + p[1] + "/" + p[2] + "/" + file;
	}

	private boolean upToDate(Path versionJson) {
		if (!Files.exists(versionJson)) return false;

		try {
			JsonObject v = gson.fromJson(new String(Files.readAllBytes(versionJson), StandardCharsets.UTF_8), JsonObject.class);
			if (!v.has("helium") || !hash.equals(v.getAsJsonObject("helium").get("bake").getAsString())) return false;

			if (!Files.exists(versionJson.resolveSibling(versionJson.getFileName().toString().replace(".json", ".jar"))) && !v.has("inheritsFrom")) return false;

			for (JsonElement l : v.getAsJsonArray("libraries")) {
				String[] c = l.getAsJsonObject().get("name").getAsString().split(":");
				if (!c[0].equals(GROUP)) continue;
				Path p = librariesDir.resolve(c[0].replace('.', '/')).resolve(c[1]).resolve(c[2]).resolve(c[1] + "-" + c[2] + ".jar");
				if (!Files.exists(p)) return false;
			}

			return true;
		} catch (Exception e) {
			return false;
		}
	}

	/** Remove jars of earlier bakes of this version (other bake ids, or mods since removed). */
	private void cleanupOldBakes() {
		Path group = librariesDir.resolve(GROUP_PATH);
		if (!Files.isDirectory(group)) return;

		try (Stream<Path> artifacts = Files.list(group)) {
			for (Path a : (Iterable<Path>) artifacts::iterator) {
				String name = a.getFileName().toString();
				if (!name.startsWith(artifactPrefix)) continue;

				try (Stream<Path> versions = Files.list(a)) {
					for (Path ver : (Iterable<Path>) versions::iterator) {
						if (writtenArtifacts.contains(name) && ver.getFileName().toString().equals(hash)) continue;
						deleteTree(ver);
					}
				}

				if (!writtenArtifacts.contains(name)) deleteTree(a);
			}
		} catch (IOException e) {
			report.add(Report.Level.INFO, "cleanup", "could not remove old bake files: " + e);
		}
	}

	private static void deleteTree(Path p) throws IOException {
		if (!Files.exists(p)) return;

		try (Stream<Path> s = Files.walk(p)) {
			List<Path> all = s.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList());
			for (Path x : all) Files.deleteIfExists(x);
		}
	}

	/**
	 * With per-version isolation (Zalith's default) the Helium version gets its own game dir,
	 * versions/<id>/. Seed it with this instance's mod configs and options so it plays the same.
	 */
	private void copyConfig(Path fabricGameDir, Path root, String outId) {
		Path versions = root.resolve("versions").toAbsolutePath().normalize();
		Path gd = fabricGameDir.toAbsolutePath().normalize();
		if (!gd.startsWith(versions) || gd.equals(versions.resolve(outId))) return;
		Path target = versions.resolve(outId);

		try {
			Path cfg = gd.resolve("config");

			if (Files.isDirectory(cfg) && !Files.exists(target.resolve("config"))) {
				try (Stream<Path> s = Files.walk(cfg)) {
					for (Path f : (Iterable<Path>) s::iterator) {
						Path dst = target.resolve("config").resolve(cfg.relativize(f).toString());
						if (Files.isDirectory(f)) Files.createDirectories(dst);
						else Files.copy(f, dst, StandardCopyOption.REPLACE_EXISTING);
					}
				}

				report.add(Report.Level.INFO, "setup", "copied config/ from " + gd + " to " + target);
			}

			Path opts = gd.resolve("options.txt");
			if (Files.exists(opts) && !Files.exists(target.resolve("options.txt"))) Files.copy(opts, target.resolve("options.txt"));
		} catch (IOException e) {
			report.add(Report.Level.INFO, "setup", "could not copy config: " + e);
		}
	}

	// ======================================================================================
	// helpers

	@SuppressWarnings("unchecked")
	private static List<Path> codeSourcePaths(ModContainer c) {
		try {
			Method m = c.getClass().getMethod("getCodeSourcePaths");
			return new ArrayList<>((Collection<Path>) m.invoke(c));
		} catch (ReflectiveOperationException | RuntimeException e) {
			try {
				return new ArrayList<>(c.getOrigin().getPaths());
			} catch (RuntimeException e2) {
				throw new IllegalStateException("can't determine code source of mod " + c.getMetadata().getId(), e2);
			}
		}
	}

	/** The set of jars/dirs Knot loads classes from (game, mods, and the libraries moved onto Knot). */
	@SuppressWarnings("unchecked")
	private static Set<Path> knotCodeSources() {
		ClassLoader cl = Baker.class.getClassLoader();

		try {
			Object delegate = null;

			for (Class<?> k = cl.getClass(); k != null && delegate == null; k = k.getSuperclass()) {
				for (Field f : k.getDeclaredFields()) {
					if (f.getName().equals("delegate")) {
						f.setAccessible(true);
						delegate = f.get(cl);
						break;
					}
				}
			}

			if (delegate == null) return Collections.emptySet();

			for (Class<?> k = delegate.getClass(); k != null; k = k.getSuperclass()) {
				try {
					Field f = k.getDeclaredField("codeSources");
					f.setAccessible(true);
					return new LinkedHashSet<>((Set<Path>) f.get(delegate));
				} catch (NoSuchFieldException ignored) {
					// keep looking up the hierarchy
				}
			}
		} catch (ReflectiveOperationException | RuntimeException e) {
			System.out.println("[Helium/WARN] can't list Knot code sources (" + e + "); libraries will not be checked for Mixin changes");
		}

		return Collections.emptySet();
	}

	private static String vanillaVersionId(Path inputGameJar, String fallback) {
		Path dir = inputGameJar.getParent();

		if (dir != null && dir.getFileName() != null && inputGameJar.getFileName().toString().equals(dir.getFileName() + ".jar")
				&& dir.getParent() != null && dir.getParent().getFileName() != null && dir.getParent().getFileName().toString().equals("versions")) {
			return dir.getFileName().toString();
		}

		return fallback;
	}

	/** <root>/versions/<id>/<id>.jar, with <root>/libraries next to it. */
	private static Path findLauncherRoot(Path inputGameJar) {
		for (Path p = inputGameJar.toAbsolutePath().getParent(); p != null; p = p.getParent()) {
			if (p.getFileName() != null && p.getFileName().toString().equals("versions") && p.getParent() != null
					&& Files.isDirectory(p.getParent().resolve("libraries"))) {
				return p.getParent();
			}
		}

		return null;
	}

	private String fingerprint(String outId, List<Path> gameJars, List<ModPlan> plans, List<Path> libs) throws Exception {
		MessageDigest md = MessageDigest.getInstance("SHA-1");
		StringBuilder sb = new StringBuilder();
		sb.append(VERSION).append('|').append(outId).append('|').append(settings.branding).append('|').append(settings.storeUncompressed).append('|').append(settings.cds).append('|').append(settings.java).append('|');
		sb.append(fabricLoaderVersion(FabricLoader.getInstance())).append('|');
		List<Path> all = new ArrayList<>(gameJars);
		all.addAll(codeSourcePaths(FabricLoader.getInstance().getModContainer(BAKER_ID).orElseThrow(IllegalStateException::new)));
		for (ModPlan p : plans) all.addAll(p.sources);
		all.addAll(libs);

		for (Path p : all) {
			sb.append(p.getFileName()).append(':');

			if (Files.isRegularFile(p)) {
				sb.append(Files.size(p)).append(':').append(Files.getLastModifiedTime(p).toMillis());
			} else {
				sb.append("dir");
			}

			sb.append('|');
		}

		byte[] d = md.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
		StringBuilder hex = new StringBuilder();
		for (int i = 0; i < 5; i++) hex.append(String.format("%02x", d[i]));
		return hex.toString();
	}

	private static String fabricLoaderVersion(FabricLoader fl) {
		return fl.getModContainer("fabricloader").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");
	}

	static String sanitize(String s) {
		return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_");
	}

	private static String stripJar(String s) {
		return s.endsWith(".jar") ? s.substring(0, s.length() - 4) : s;
	}

	private static boolean isIllegalClassLoad(Throwable t) {
		for (Throwable c = t; c != null; c = c.getCause()) {
			if (c.getClass().getSimpleName().equals("IllegalClassLoadError")) return true;
		}

		return false;
	}

	private static String rootMessage(Throwable t) {
		Throwable c = t;
		while (c.getCause() != null && c.getCause() != c) c = c.getCause();
		return c.getClass().getSimpleName() + ": " + c.getMessage();
	}

	private static JsonArray strings(Collection<String> c) {
		JsonArray a = new JsonArray();
		for (String s : c) a.add(s);
		return a;
	}

	private static JsonObject map(Map<String, String> m) {
		JsonObject o = new JsonObject();
		for (Map.Entry<String, String> e : m.entrySet()) o.addProperty(e.getKey(), e.getValue());
		return o;
	}

	private static JsonArray people(Collection<Person> ps) {
		JsonArray a = new JsonArray();

		for (Person p : ps) {
			JsonObject o = new JsonObject();
			o.addProperty("name", p.getName());
			o.add("contact", map(p.getContact().asMap()));
			a.add(o);
		}

		return a;
	}

	private static JsonElement toJson(CustomValue v) {
		switch (v.getType()) {
		case OBJECT: {
			JsonObject o = new JsonObject();
			for (Map.Entry<String, CustomValue> e : v.getAsObject()) o.add(e.getKey(), toJson(e.getValue()));
			return o;
		}
		case ARRAY: {
			JsonArray a = new JsonArray();
			for (CustomValue e : v.getAsArray()) a.add(toJson(e));
			return a;
		}
		case STRING: return new JsonPrimitive(v.getAsString());
		case NUMBER: return new JsonPrimitive(v.getAsNumber());
		case BOOLEAN: return new JsonPrimitive(v.getAsBoolean());
		default: return JsonNull.INSTANCE;
		}
	}

}
