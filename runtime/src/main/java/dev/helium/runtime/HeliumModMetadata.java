package dev.helium.runtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.JsonElement;

import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.ContactInformation;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModEnvironment;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.api.metadata.Person;
import net.fabricmc.loader.api.metadata.version.VersionInterval;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.fabricmc.loader.impl.util.version.StringVersion;
import net.fabricmc.loader.impl.util.version.VersionIntervalImpl;
import net.fabricmc.loader.impl.util.version.VersionParser;

/** Immutable mod metadata rebuilt from the bake manifest. */
final class HeliumModMetadata implements ModMetadata {
	private final BakeManifest.Mod m;
	private final Version version;
	private final List<Person> authors;
	private final List<Person> contributors;
	private final List<ModDependency> deps;
	private final Map<String, CustomValue> custom;

	HeliumModMetadata(BakeManifest.Mod m) {
		this.m = m;
		this.version = parseVersion(m.version);
		this.authors = people(m.authors);
		this.contributors = people(m.contributors);
		this.deps = new ArrayList<>();

		for (BakeManifest.Dependency d : m.dependencies) {
			try {
				deps.add(new Dep(d));
			} catch (VersionParsingException e) {
				Log.debug("ignoring unparsable dependency %s -> %s: %s", m.id, d.modId, e);
			}
		}

		Map<String, CustomValue> c = new LinkedHashMap<>();
		for (Map.Entry<String, JsonElement> e : m.custom.entrySet()) c.put(e.getKey(), JsonCustomValue.of(e.getValue()));
		this.custom = Collections.unmodifiableMap(c);
	}

	static Version parseVersion(String s) {
		try {
			return VersionParser.parse(s, false);
		} catch (VersionParsingException e) {
			return new StringVersion(s);
		}
	}

	private static List<Person> people(List<BakeManifest.Person> src) {
		List<Person> out = new ArrayList<>(src.size());

		for (BakeManifest.Person p : src) {
			final String name = p.name;
			final ContactInformation contact = new Contact(p.contact);
			out.add(new Person() {
				@Override public String getName() { return name; }
				@Override public ContactInformation getContact() { return contact; }
			});
		}

		return Collections.unmodifiableList(out);
	}

	@Override public String getType() { return m.type; }
	@Override public String getId() { return m.id; }
	@Override public Collection<String> getProvides() { return Collections.unmodifiableList(m.provides); }
	@Override public Version getVersion() { return version; }

	@Override
	public ModEnvironment getEnvironment() {
		if ("client".equals(m.environment)) return ModEnvironment.CLIENT;
		if ("server".equals(m.environment)) return ModEnvironment.SERVER;
		return ModEnvironment.UNIVERSAL;
	}

	@Override public Collection<ModDependency> getDependencies() { return Collections.unmodifiableList(deps); }
	@Override public String getName() { return m.name != null ? m.name : m.id; }
	@Override public String getDescription() { return m.description != null ? m.description : ""; }
	@Override public Collection<Person> getAuthors() { return authors; }
	@Override public Collection<Person> getContributors() { return contributors; }
	@Override public ContactInformation getContact() { return new Contact(m.contact); }
	@Override public Collection<String> getLicense() { return Collections.unmodifiableList(m.license); }

	@Override
	public Optional<String> getIconPath(int size) {
		if (m.icons.isEmpty()) return Optional.empty();
		// same rule as Fabric: smallest icon >= size, else the largest one
		String best = null;
		int bestSize = -1;
		String largest = null;
		int largestSize = -1;

		for (Map.Entry<String, String> e : m.icons.entrySet()) {
			int s;

			try {
				s = Integer.parseInt(e.getKey());
			} catch (NumberFormatException ex) {
				s = 0;
			}

			if (s >= size && (best == null || s < bestSize)) { best = e.getValue(); bestSize = s; }
			if (s > largestSize) { largest = e.getValue(); largestSize = s; }
		}

		return Optional.ofNullable(best != null ? best : largest);
	}

	@Override public boolean containsCustomValue(String key) { return custom.containsKey(key); }
	@Override public CustomValue getCustomValue(String key) { return custom.get(key); }
	@Override public Map<String, CustomValue> getCustomValues() { return custom; }
	@Override @Deprecated public boolean containsCustomElement(String key) { return custom.containsKey(key); }

	static final class Contact implements ContactInformation {
		private final Map<String, String> map;

		Contact(Map<String, String> map) { this.map = Collections.unmodifiableMap(new LinkedHashMap<>(map)); }

		@Override public Optional<String> get(String key) { return Optional.ofNullable(map.get(key)); }
		@Override public Map<String, String> asMap() { return map; }
	}

	static final class Dep implements ModDependency {
		private final Kind kind;
		private final String modId;
		private final Collection<VersionPredicate> predicates;

		Dep(BakeManifest.Dependency d) throws VersionParsingException {
			Kind k = Kind.parse(d.kind);
			this.kind = k != null ? k : Kind.DEPENDS;
			this.modId = d.modId;
			this.predicates = Collections.unmodifiableCollection(VersionPredicate.parse(d.predicates));
		}

		@Override public Kind getKind() { return kind; }
		@Override public String getModId() { return modId; }

		@Override
		public boolean matches(Version version) {
			for (VersionPredicate p : predicates) {
				if (p.test(version)) return true;
			}

			return predicates.isEmpty();
		}

		@Override public Collection<VersionPredicate> getVersionRequirements() { return predicates; }

		@Override
		public List<VersionInterval> getVersionIntervals() {
			List<VersionInterval> ret = Collections.emptyList();

			for (VersionPredicate p : predicates) {
				ret = VersionInterval.or(ret, p.getInterval());
			}

			return ret;
		}

		@Override
		public String toString() {
			return kind.getKey() + " " + modId + " " + predicates;
		}
	}
}
