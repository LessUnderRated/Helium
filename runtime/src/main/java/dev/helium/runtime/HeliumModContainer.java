package dev.helium.runtime;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.FabricLoaderImpl;

/** A mod as seen by other mods. Its root path is the baked jar, opened lazily as a zip file system. */
public final class HeliumModContainer implements ModContainer {
	private final BakeManifest.Mod spec;
	private final HeliumModMetadata metadata;
	private final Path jar; // may be null (java, or a mod whose jar could not be located)
	private volatile List<Path> roots;

	HeliumModContainer(BakeManifest.Mod spec, Path jar) {
		this.spec = spec;
		this.metadata = new HeliumModMetadata(spec);
		this.jar = jar;
	}

	BakeManifest.Mod spec() { return spec; }
	Path jar() { return jar; }

	@Override public ModMetadata getMetadata() { return metadata; }

	@Override
	public List<Path> getRootPaths() {
		List<Path> r = roots;
		if (r != null) return r;

		synchronized (this) {
			if (roots != null) return roots;

			if (jar == null) {
				roots = Collections.emptyList();
			} else if (Files.isDirectory(jar)) {
				roots = Collections.singletonList(jar);
			} else {
				try {
					FileSystem fs = FileSystems.newFileSystem(jar, (ClassLoader) null);
					roots = Collections.singletonList(fs.getRootDirectories().iterator().next());
				} catch (IOException e) {
					throw new RuntimeException("Helium: can't open " + jar + " for mod " + spec.id, e);
				}
			}

			return roots;
		}
	}

	@Override
	public ModOrigin getOrigin() {
		final List<Path> paths = jar == null ? Collections.emptyList() : Collections.singletonList(jar);
		return new ModOrigin() {
			@Override public Kind getKind() { return Kind.PATH; }
			@Override public List<Path> getPaths() { return paths; }
			@Override public String getParentModId() { throw new UnsupportedOperationException("kind PATH"); }
			@Override public String getParentSubLocation() { throw new UnsupportedOperationException("kind PATH"); }
			@Override public String toString() { return paths.toString(); }
		};
	}

	@Override
	public Optional<ModContainer> getContainingMod() {
		return spec.parent == null ? Optional.empty() : FabricLoaderImpl.INSTANCE.getModContainer(spec.parent);
	}

	@Override
	public Collection<ModContainer> getContainedMods() {
		List<ModContainer> out = new ArrayList<>();

		for (ModContainer c : FabricLoaderImpl.INSTANCE.getAllMods()) {
			if (spec.id.equals(((HeliumModContainer) c).spec.parent)) out.add(c);
		}

		return out;
	}

	@Override
	@Deprecated
	public Path getRootPath() {
		List<Path> r = getRootPaths();
		if (r.isEmpty()) throw new UnsupportedOperationException("mod " + spec.id + " has no root path");
		return r.get(0);
	}

	@Override
	@Deprecated
	public Path getPath(String file) {
		Optional<Path> p = findPath(file);
		return p.orElseGet(() -> getRootPath().resolve(file.replace("/", getRootPath().getFileSystem().getSeparator())));
	}

	@Override
	public String toString() {
		return spec.id + " " + spec.version;
	}
}
