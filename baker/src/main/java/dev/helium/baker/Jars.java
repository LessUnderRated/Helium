package dev.helium.baker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Deterministic jar writing (fixed timestamps, no duplicate entries). */
final class Jars {
	private static final long EPOCH = 315532800000L + 86400000L; // 1980-01-02, inside the DOS date range

	private Jars() { }

	static byte[] readAll(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(in.available(), 8192));
		byte[] buf = new byte[16384];
		int n;
		while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
		return out.toByteArray();
	}

	static final class Writer implements AutoCloseable {
		final Path path;
		private final ZipOutputStream zip;
		private final boolean storeClasses;
		private final Set<String> names = new HashSet<>();

		Writer(Path path, boolean storeClasses) throws IOException {
			this.path = path;
			Files.createDirectories(path.getParent());
			OutputStream os = Files.newOutputStream(path);
			this.zip = new ZipOutputStream(new java.io.BufferedOutputStream(os, 1 << 16));
			this.zip.setLevel(Deflater.BEST_SPEED);
			this.storeClasses = storeClasses;
		}

		boolean contains(String name) {
			return names.contains(name);
		}

		void put(String name, byte[] data) throws IOException {
			if (!names.add(name)) return;
			ensureDirs(name);
			ZipEntry e = new ZipEntry(name);
			e.setTime(EPOCH);

			if (storeClasses && name.endsWith(".class")) {
				CRC32 crc = new CRC32();
				crc.update(data);
				e.setMethod(ZipEntry.STORED);
				e.setSize(data.length);
				e.setCompressedSize(data.length);
				e.setCrc(crc.getValue());
			}

			zip.putNextEntry(e);
			zip.write(data);
			zip.closeEntry();
		}

		private void ensureDirs(String name) throws IOException {
			int idx = 0;

			while ((idx = name.indexOf('/', idx) + 1) > 0) {
				String dir = name.substring(0, idx);
				if (!names.add(dir)) continue;
				ZipEntry d = new ZipEntry(dir);
				d.setTime(EPOCH);
				zip.putNextEntry(d);
				zip.closeEntry();
			}
		}

		@Override
		public void close() throws IOException {
			zip.close();
		}
	}
}
