package dev.helium.baker;

import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/** Collects every class a class file references, plus member references into the loader API. */
final class RefCollector extends Remapper {
	private final Set<String> classes;
	private final Set<String> members;
	/** loader classes/members referenced from code that runs directly (not only inside lambdas) */
	private Set<String> eagerLoaderRefs = new java.util.HashSet<>();
	private boolean inLambda;

	RefCollector(Set<String> classes, Set<String> members) {
		this.classes = classes;
		this.members = members;
	}

	/** Loader references made outside lambda bodies. Lambdas are deferred code, usually behind a check. */
	Set<String> eagerLoaderRefs() {
		return eagerLoaderRefs;
	}

	void eagerLoaderRefs(Set<String> target) {
		eagerLoaderRefs = target;
	}

	static boolean isLoaderApi(String owner) {
		return owner.startsWith("net/fabricmc/loader/") || owner.startsWith("net/fabricmc/api/");
	}

	@Override
	public String map(String internalName) {
		if (internalName != null && !internalName.isEmpty() && internalName.charAt(0) != '[') {
			classes.add(internalName);
			if (!inLambda && isLoaderApi(internalName)) eagerLoaderRefs.add(internalName);
		}
		return internalName;
	}

	@Override
	public String mapMethodName(String owner, String name, String descriptor) {
		if (owner != null && isLoaderApi(owner) && owner.charAt(0) != '[') {
			members.add(owner + '.' + name + descriptor);
			if (!inLambda) eagerLoaderRefs.add(owner + '.' + name + descriptor);
		}
		return name;
	}

	@Override
	public String mapFieldName(String owner, String name, String descriptor) {
		if (owner != null && isLoaderApi(owner)) {
			members.add(owner + '#' + name + ':' + descriptor);
			if (!inLambda) eagerLoaderRefs.add(owner + '#' + name + ':' + descriptor);
		}
		return name;
	}

	void scan(byte[] classBytes) {
		ClassVisitor sink = new ClassVisitor(Opcodes.ASM9) {
			@Override
			public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exc) {
				return new MethodVisitor(Opcodes.ASM9) { };
			}

			@Override
			public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
				return new FieldVisitor(Opcodes.ASM9) { };
			}
		};

		inLambda = false;
		new ClassReader(classBytes).accept(new ClassRemapper(sink, this) {
			@Override
			public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] exc) {
				inLambda = name.startsWith("lambda$");
				return super.visitMethod(access, name, desc, sig, exc);
			}

			@Override
			public void visitInnerClass(String name, String outerName, String innerName, int access) {
				// InnerClasses is metadata: it names nested classes of anything used, loads nothing
				boolean was = inLambda;
				inLambda = true;
				super.visitInnerClass(name, outerName, innerName, access);
				inLambda = was;
			}

			@Override
			protected MethodVisitor createMethodRemapper(MethodVisitor mv) {
				return new org.objectweb.asm.commons.MethodRemapper(Opcodes.ASM9, mv, RefCollector.this) {
					@Override
					public void visitInvokeDynamicInsn(String name, String desc, org.objectweb.asm.Handle bsm, Object... args) {
						// creating a lambda: its types matter only on the path that creates it
						boolean was = inLambda;
						inLambda = true;
						super.visitInvokeDynamicInsn(name, desc, bsm, args);
						inLambda = was;
					}
				};
			}

			@Override
			public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
				inLambda = false;
				return super.visitField(access, name, desc, sig, value);
			}
		}, ClassReader.SKIP_FRAMES);
		inLambda = false;
	}
}
