package heliumtest;

import com.chocohead.mm.api.ClassTinkerers;

public class Riser implements Runnable {
	@Override
	public void run() {
		ClassTinkerers.enumBuilder("net.minecraft.class_1814", "Lnet/minecraft/class_124;")
				.addEnum("HELIUM_TEST", () -> new Object[] {aqua()}).build();
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	static Object aqua() {
		try {
			return Enum.valueOf((Class) Class.forName("net.minecraft.class_124"), "AQUA");
		} catch (ClassNotFoundException e) {
			throw new RuntimeException(e);
		}
	}
}
