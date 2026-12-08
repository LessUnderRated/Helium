package dev.helium.baker;

import java.nio.file.Path;
import java.nio.file.Paths;

/** All knobs are system properties so they can be set from any launcher's JVM-arguments box. */
final class BakeSettings {
	/** id of the version to create, default "<vanilla id>-helium". */
	String versionId;
	/** launcher root holding versions/ and libraries/; default derived from the game jar location. */
	Path root;
	/** branding shown in F3 / sent to servers ("" keeps vanilla's). */
	String branding;
	/** copy config/ and options.txt into an isolated Helium game dir if absent there. */
	boolean copyConfig;
	/** store classes uncompressed: no inflate work when classes load, bigger jars. */
	boolean storeUncompressed;
	/** add AppCDS (-XX:+AutoCreateSharedArchive) to the version's JVM arguments. Java 19+ only. */
	boolean cds;
	/** Java major version the Helium version asks the launcher for (0 = same as Minecraft's). */
	int java;
	/** write versions/<id>/log4j2.xml with a filter for Zalith's GLFW event-wait message */
	boolean logFilter;

	static BakeSettings fromSystemProperties() {
		BakeSettings s = new BakeSettings();
		s.versionId = blankToNull(System.getProperty("helium.id"));
		String root = blankToNull(System.getProperty("helium.root"));
		s.root = root == null ? null : Paths.get(root);
		s.branding = System.getProperty("helium.branding", "helium");
		s.copyConfig = !"false".equals(System.getProperty("helium.copyConfig"));
		s.storeUncompressed = Boolean.getBoolean("helium.store");
		s.cds = Boolean.getBoolean("helium.cds");
		s.java = Integer.getInteger("helium.java", 0);
		s.logFilter = !"false".equals(System.getProperty("helium.logFilter"));
		return s;
	}

	private static String blankToNull(String s) {
		return s == null || s.trim().isEmpty() ? null : s.trim();
	}
}
