package dev.helium.runtime;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;

final class HeliumEntrypointContainer<T> implements EntrypointContainer<T> {
	private final T instance;
	private final ModContainer provider;
	private final String definition;

	HeliumEntrypointContainer(T instance, ModContainer provider, String definition) {
		this.instance = instance;
		this.provider = provider;
		this.definition = definition;
	}

	@Override public T getEntrypoint() { return instance; }
	@Override public ModContainer getProvider() { return provider; }
	@Override public String getDefinition() { return definition; }
}
