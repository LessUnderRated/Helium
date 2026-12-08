package dev.helium.runtime.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Map;

import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.CustomValue;
import net.fabricmc.loader.impl.FabricLoaderImpl;

import dev.helium.runtime.Log;

/**
 * Manningham Mills (mod id "mm") adds enum entries while Mixin transforms the enum class. The
 * baked enum's static initializer then reads each new entry's constructor arguments from
 * {@code EnumExtender.POOL}, a map of live objects that mm fills during that transformation.
 * Live objects cannot be baked, so at startup Helium re-runs the mods' early risers, which
 * register the same additions with mm's {@code ClassTinkerers}, and fills POOL from them with
 * the key mm itself uses. Everything else an early riser registers (class transformations,
 * replacements) is already in the baked classes and is ignored.
 */
public final class ManninghamMills {
	private ManninghamMills() { }

	public static void restore(FabricLoaderImpl loader) {
		if (!loader.isModLoaded("mm")) return;
		ClassLoader cl = ManninghamMills.class.getClassLoader();
		long t0 = System.nanoTime();

		try {
			Class<?> tinkerers = Class.forName("com.chocohead.mm.api.ClassTinkerers", true, cl);
			Class<?> extender = Class.forName("com.chocohead.mm.EnumExtender", true, cl);

			runEarlyRisers(loader, cl);

			Object instance = tinkerers.getField("INSTANCE").get(null);
			Field enumsField = tinkerers.getDeclaredField("enumExtensions");
			enumsField.setAccessible(true);
			Collection<?> adders = (Collection<?>) enumsField.get(instance);
			@SuppressWarnings("unchecked")
			Map<String, Object[]> pool = (Map<String, Object[]>) extender.getField("POOL").get(null);
			int entries = 0;

			for (Object adder : adders) {
				Class<?> ac = adder.getClass();
				if (!(Boolean) ac.getMethod("hasParameters").invoke(adder)) continue;
				String type = (String) ac.getField("type").get(adder);

				for (Object addition : (Collection<?>) ac.getMethod("getAdditions").invoke(adder)) {
					Class<?> xc = addition.getClass();
					String name = (String) xc.getField("name").get(addition);
					Method params = xc.getMethod("getParameters");
					params.setAccessible(true);
					pool.put(type + '#' + name, (Object[]) params.invoke(addition));
					entries++;
				}
			}

			Log.info("mm: restored %d enum additions from %d builders (%.0f ms)", entries, adders.size(), (System.nanoTime() - t0) / 1e6);
		} catch (Throwable t) {
			Log.warn("mm: could not restore enum additions (%s); enums extended by mods will fail to load", t);
		}
	}

	private static void runEarlyRisers(FabricLoaderImpl loader, ClassLoader cl) throws ReflectiveOperationException {
		for (Runnable r : loader.getEntrypoints("mm:early_risers", Runnable.class)) r.run();

		for (ModContainer mod : loader.getAllMods()) {
			if (!mod.getMetadata().containsCustomValue("mm:early_risers")) continue;

			for (CustomValue riser : mod.getMetadata().getCustomValue("mm:early_risers").getAsArray()) {
				Class<?> c = Class.forName(riser.getAsString(), true, cl);
				((Runnable) c.getDeclaredConstructor().newInstance()).run();
			}
		}
	}
}
