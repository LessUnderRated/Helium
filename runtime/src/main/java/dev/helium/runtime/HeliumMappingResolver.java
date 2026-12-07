package dev.helium.runtime;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import net.fabricmc.loader.api.MappingResolver;

/**
 * Baked classes already live in the runtime namespace Fabric chose at bake time, so
 * mapping from that namespace is the identity. Other namespaces are not bundled (they
 * would cost tens of MB of RAM); such lookups return the input unchanged and are logged.
 */
final class HeliumMappingResolver implements MappingResolver {
	private final String runtime;
	private final Set<String> namespaces;

	HeliumMappingResolver(String runtime, Collection<String> namespaces) {
		this.runtime = runtime;
		Set<String> ns = new LinkedHashSet<>(namespaces);
		ns.add(runtime);
		this.namespaces = Collections.unmodifiableSet(ns);
	}

	@Override public Collection<String> getNamespaces() { return namespaces; }
	@Override public String getCurrentRuntimeNamespace() { return runtime; }

	private void check(String ns) {
		if (!runtime.equals(ns)) Log.debug("mapping from namespace %s is not available in Helium; returning name unchanged", ns);
	}

	@Override public String mapClassName(String namespace, String className) { check(namespace); return className; }
	@Override public String unmapClassName(String targetNamespace, String className) { check(targetNamespace); return className; }
	@Override public String mapFieldName(String namespace, String owner, String name, String descriptor) { check(namespace); return name; }
	@Override public String mapMethodName(String namespace, String owner, String name, String descriptor) { check(namespace); return name; }
}
