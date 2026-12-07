package dev.helium.baker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Human-readable bake report: what was converted, and what might not work without Fabric. */
final class Report {
	enum Level { ERROR, WARN, INFO }

	static final class Item {
		final Level level;
		final String source;
		final String message;

		Item(Level level, String source, String message) {
			this.level = level;
			this.source = source;
			this.message = message;
		}
	}

	final List<Item> items = new ArrayList<>();
	final Map<String, String> summary = new LinkedHashMap<>();
	final List<String> sourceLines = new ArrayList<>();

	void add(Level level, String source, String message) {
		items.add(new Item(level, source, message));
		if (level != Level.INFO) System.out.println("[Helium/" + level + "] " + source + ": " + message);
	}

	long count(Level level) {
		return items.stream().filter(i -> i.level == level).count();
	}

	String render() {
		StringBuilder sb = new StringBuilder();
		sb.append("Helium bake report\n==================\n\n");
		summary.forEach((k, v) -> sb.append(String.format("%-22s %s%n", k + ":", v)));
		sb.append("\nBaked sources\n-------------\n");
		for (String l : sourceLines) sb.append(l).append('\n');

		for (Level level : Level.values()) {
			sb.append('\n').append(level).append(" (").append(count(level)).append(")\n");
			sb.append(level == Level.ERROR ? "  -> will probably crash or misbehave under Helium\n"
					: level == Level.WARN ? "  -> works only if the code path is never taken; check this mod in game\n"
					: "  -> references to classes that do not exist; normally optional integrations guarded by isModLoaded()\n");
			Map<String, TreeSet<String>> bySource = new LinkedHashMap<>();
			for (Item i : items) if (i.level == level) bySource.computeIfAbsent(i.source, k -> new TreeSet<>()).add(i.message);

			bySource.forEach((src, msgs) -> {
				sb.append("  [").append(src).append("]\n");
				int n = 0;

				for (String m : msgs) {
					if (level == Level.INFO && ++n > 25) {
						sb.append("    ... and ").append(msgs.size() - 25).append(" more\n");
						break;
					}

					sb.append("    ").append(m).append('\n');
				}
			});
		}

		return sb.toString();
	}

	void write(Path file) throws IOException {
		Files.createDirectories(file.getParent());
		Files.write(file, render().getBytes(StandardCharsets.UTF_8));
	}
}
