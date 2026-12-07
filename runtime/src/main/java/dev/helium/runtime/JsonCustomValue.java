package dev.helium.runtime;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import net.fabricmc.loader.api.metadata.CustomValue;

/** {@link CustomValue} backed by a Gson tree (the "custom" block of fabric.mod.json). */
abstract class JsonCustomValue implements CustomValue {
	static CustomValue of(JsonElement e) {
		if (e == null || e.isJsonNull()) return NullValue.INSTANCE;
		if (e.isJsonObject()) return new Obj(e.getAsJsonObject());
		if (e.isJsonArray()) return new Arr(e.getAsJsonArray());
		JsonPrimitive p = e.getAsJsonPrimitive();
		if (p.isBoolean()) return new Prim(CvType.BOOLEAN, p);
		if (p.isNumber()) return new Prim(CvType.NUMBER, p);
		return new Prim(CvType.STRING, p);
	}

	@Override public CvObject getAsObject() { throw new ClassCastException("can't convert " + getType() + " to object"); }
	@Override public CvArray getAsArray() { throw new ClassCastException("can't convert " + getType() + " to array"); }
	@Override public String getAsString() { throw new ClassCastException("can't convert " + getType() + " to string"); }
	@Override public Number getAsNumber() { throw new ClassCastException("can't convert " + getType() + " to number"); }
	@Override public boolean getAsBoolean() { throw new ClassCastException("can't convert " + getType() + " to boolean"); }

	static final class NullValue extends JsonCustomValue {
		static final NullValue INSTANCE = new NullValue();
		@Override public CvType getType() { return CvType.NULL; }
	}

	static final class Prim extends JsonCustomValue {
		private final CvType type;
		private final JsonPrimitive p;

		Prim(CvType type, JsonPrimitive p) { this.type = type; this.p = p; }

		@Override public CvType getType() { return type; }

		@Override public String getAsString() {
			if (type != CvType.STRING) return super.getAsString();
			return p.getAsString();
		}

		@Override public Number getAsNumber() {
			if (type != CvType.NUMBER) return super.getAsNumber();
			return p.getAsNumber();
		}

		@Override public boolean getAsBoolean() {
			if (type != CvType.BOOLEAN) return super.getAsBoolean();
			return p.getAsBoolean();
		}
	}

	static final class Obj extends JsonCustomValue implements CvObject {
		private final Map<String, CustomValue> map = new LinkedHashMap<>();

		Obj(JsonObject o) {
			for (Map.Entry<String, JsonElement> e : o.entrySet()) map.put(e.getKey(), of(e.getValue()));
		}

		@Override public CvType getType() { return CvType.OBJECT; }
		@Override public CvObject getAsObject() { return this; }
		@Override public int size() { return map.size(); }
		@Override public boolean containsKey(String key) { return map.containsKey(key); }
		@Override public CustomValue get(String key) { return map.get(key); }

		@Override
		public Iterator<Map.Entry<String, CustomValue>> iterator() {
			List<Map.Entry<String, CustomValue>> l = new ArrayList<>(map.size());
			for (Map.Entry<String, CustomValue> e : map.entrySet()) l.add(new AbstractMap.SimpleImmutableEntry<>(e));
			return l.iterator();
		}
	}

	static final class Arr extends JsonCustomValue implements CvArray {
		private final List<CustomValue> list = new ArrayList<>();

		Arr(JsonArray a) {
			for (JsonElement e : a) list.add(of(e));
		}

		@Override public CvType getType() { return CvType.ARRAY; }
		@Override public CvArray getAsArray() { return this; }
		@Override public int size() { return list.size(); }
		@Override public CustomValue get(int index) { return list.get(index); }
		@Override public Iterator<CustomValue> iterator() { return java.util.Collections.unmodifiableList(list).iterator(); }
	}
}
