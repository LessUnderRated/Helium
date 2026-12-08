package heliumtest;

import net.fabricmc.api.ModInitializer;

public class Init implements ModInitializer {
	@Override
	@SuppressWarnings({"unchecked", "rawtypes"})
	public void onInitialize() {
		try {
			Class c = Class.forName("net.minecraft.class_1814");
			Object e = Enum.valueOf(c, "HELIUM_TEST");
			Object fmt = c.getField("field_8908").get(e);
			System.out.println("[mmtest] OK " + e + " formatting=" + fmt + " values=" + ((Object[]) c.getMethod("values").invoke(null)).length);
		} catch (Throwable t) {
			System.out.println("[mmtest] FAIL " + t);
		}
	}
}
