package dev.helium.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import net.fabricmc.loader.api.ObjectShare;

final class HeliumObjectShare implements ObjectShare {
	private final Map<String, Object> values = new HashMap<>();
	private final Map<String, List<BiConsumer<String, Object>>> pending = new HashMap<>();

	@Override
	public synchronized Object get(String key) {
		return values.get(key);
	}

	@Override
	public void whenAvailable(String key, BiConsumer<String, Object> consumer) {
		Object v;

		synchronized (this) {
			v = values.get(key);

			if (v == null) {
				pending.computeIfAbsent(key, k -> new ArrayList<>()).add(consumer);
				return;
			}
		}

		consumer.accept(key, v);
	}

	@Override
	public Object put(String key, Object value) {
		if (value == null) throw new NullPointerException("value");
		Object prev;
		List<BiConsumer<String, Object>> waiting;

		synchronized (this) {
			prev = values.put(key, value);
			waiting = pending.remove(key);
		}

		if (waiting != null) waiting.forEach(c -> c.accept(key, value));
		return prev;
	}

	@Override
	public Object putIfAbsent(String key, Object value) {
		synchronized (this) {
			Object prev = values.get(key);
			if (prev != null) return prev;
		}

		put(key, value);
		return null;
	}

	@Override
	public synchronized Object remove(String key) {
		return values.remove(key);
	}
}
