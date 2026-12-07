package dev.helium.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonElement;

/**
 * Everything Fabric Loader worked out at bake time (mod list, metadata, entrypoints),
 * frozen into {@code helium/manifest.json} inside the runtime jar. Deserialized with Gson.
 */
public final class BakeManifest {
	public int format = 1;
	public String heliumVersion;
	public String fabricLoaderVersion;
	public String gameVersion;
	public String gameMain = "net.minecraft.client.main.Main";
	public String envType = "CLIENT";
	public String runtimeNamespace = "official";
	public List<String> namespaces = new ArrayList<>();
	public String branding = "helium";
	public String mixinExtrasVersion;
	public Map<String, String> languageAdapters = new LinkedHashMap<>();
	public List<Mod> mods = new ArrayList<>();
	public List<MixinPlugin> mixinPlugins = new ArrayList<>();

	public static final class MixinPlugin {
		public String config;
		public String mod;
		public String mixinPackage;
		public String className;
	}

	public static final class Mod {
		public String id;
		public String version;
		public String type = "fabric";
		/** builtin mods (minecraft, java, fabricloader) have no own jar unless noted. */
		public boolean builtin;
		/** jar file name of the baked mod, looked up on java.class.path. */
		public String file;
		/** path of that jar relative to the libraries directory (fallback lookup). */
		public String libraryPath;
		public String parent;
		public String name;
		public String description;
		public String environment = "*";
		public List<String> provides = new ArrayList<>();
		public List<String> license = new ArrayList<>();
		public List<Person> authors = new ArrayList<>();
		public List<Person> contributors = new ArrayList<>();
		public Map<String, String> contact = new LinkedHashMap<>();
		public Map<String, String> icons = new LinkedHashMap<>();
		public List<Dependency> dependencies = new ArrayList<>();
		public Map<String, JsonElement> custom = new LinkedHashMap<>();
		public Map<String, List<Entrypoint>> entrypoints = new LinkedHashMap<>();
	}

	public static final class Person {
		public String name;
		public Map<String, String> contact = new LinkedHashMap<>();
	}

	public static final class Dependency {
		public String kind;
		public String modId;
		public List<String> predicates = new ArrayList<>();
	}

	public static final class Entrypoint {
		public String adapter = "default";
		public String value;
	}
}
