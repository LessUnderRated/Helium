package dev.helium.baker;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** Structure of the Helium runtime jar, used to prove that every loader-API call a mod makes exists. */
final class RuntimeIndex {
	static final class Info {
		String superName;
		List<String> interfaces = new ArrayList<>();
		Set<String> members = new HashSet<>();
	}

	final Map<String, Info> classes = new HashMap<>();

	static RuntimeIndex read(InputStream jar) throws IOException {
		RuntimeIndex idx = new RuntimeIndex();

		try (ZipInputStream zin = new ZipInputStream(jar)) {
			ZipEntry e;

			while ((e = zin.getNextEntry()) != null) {
				if (!e.getName().endsWith(".class")) continue;
				byte[] b = Jars.readAll(zin);
				Info info = new Info();
				new ClassReader(b).accept(new ClassVisitor(Opcodes.ASM9) {
					String name;

					@Override
					public void visit(int v, int access, String name, String sig, String superName, String[] itf) {
						this.name = name;
						info.superName = superName;
						if (itf != null) for (String i : itf) info.interfaces.add(i);
						idx.classes.put(name, info);
					}

					@Override
					public MethodVisitor visitMethod(int access, String n, String d, String s, String[] x) {
						info.members.add(n + d);
						return null;
					}

					@Override
					public FieldVisitor visitField(int access, String n, String d, String s, Object v) {
						info.members.add("#" + n + ':' + d);
						return null;
					}
				}, ClassReader.SKIP_CODE);
			}
		}

		return idx;
	}

	boolean hasClass(String name) {
		return classes.containsKey(name);
	}

	/** member is "owner.nameDesc" or "owner#name:desc" as produced by {@link RefCollector}. */
	boolean hasMember(String ref) {
		int dot = ref.indexOf('.');
		int hash = ref.indexOf('#');
		boolean field = hash >= 0 && (dot < 0 || hash < dot);
		int split = field ? hash : dot;
		String owner = ref.substring(0, split);
		String key = field ? "#" + ref.substring(split + 1) : ref.substring(split + 1);
		return find(owner, key, new HashSet<>());
	}

	private boolean find(String owner, String key, Set<String> seen) {
		if (!seen.add(owner)) return false;
		Info info = classes.get(owner);
		if (info == null) return !RefCollector.isLoaderApi(owner); // left the runtime (e.g. java/lang/Object): assume JDK provides it
		if (info.members.contains(key)) return true;
		if (info.superName != null && find(info.superName, key, seen)) return true;
		for (String i : info.interfaces) if (find(i, key, seen)) return true;
		return false;
	}
}
