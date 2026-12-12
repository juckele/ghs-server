package de.champonthis.ghs.server.businesslogic.merge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A path in a game state's JSON tree. Each segment is either a field of an object or an entry of a list that is
 * matched by identity ({@link ListMatching}), never a list index.
 */
public record JsonPath(List<Segment> segments) {

	public static final JsonPath ROOT = new JsonPath(List.of());

	public sealed interface Segment permits Field, Entry {
	}

	/**
	 * A field of an object.
	 */
	public record Field(String name) implements Segment {

		@Override
		public String toString() {
			return name;
		}

	}

	/**
	 * An entry of a list matched by identity. Two entries are the same when their keys are, the name is only what
	 * collision group names are built from. Both are usually the same, an objective container is matched by its
	 * uuid but named by its figure id.
	 */
	public record Entry(String key, String name) implements Segment {

		@Override
		public boolean equals(Object other) {
			return other instanceof Entry entry && entry.key.equals(key);
		}

		@Override
		public int hashCode() {
			return key.hashCode();
		}

		@Override
		public String toString() {
			return "[" + key + "]";
		}

	}

	public JsonPath {
		segments = Collections.unmodifiableList(new ArrayList<>(segments));
	}

	/**
	 * Parses a path such as {@code characters/[gh-brute]/health}, an entry's key in brackets. The entry is named by
	 * its key.
	 */
	public static JsonPath parse(String path) {
		List<Segment> segments = new ArrayList<>();
		int i = 0;
		while (i < path.length()) {
			if (path.charAt(i) == '[') {
				// a key may hold slashes, as a counter row's does
				int end = path.indexOf(']', i);
				if (end < 0 || (end + 1 < path.length() && path.charAt(end + 1) != '/')) {
					throw new IllegalArgumentException("invalid path: " + path);
				}
				String key = path.substring(i + 1, end);
				segments.add(new Entry(key, key));
				i = end + 2;
			} else {
				int end = path.indexOf('/', i);
				end = end < 0 ? path.length() : end;
				segments.add(new Field(path.substring(i, end)));
				i = end + 1;
			}
		}
		return new JsonPath(segments);
	}

	public JsonPath field(String name) {
		return append(new Field(name));
	}

	public JsonPath entry(String key, String name) {
		return append(new Entry(key, name));
	}

	public int size() {
		return segments.size();
	}

	public Segment last() {
		return segments.get(segments.size() - 1);
	}

	public JsonPath parent() {
		return prefix(segments.size() - 1);
	}

	public JsonPath prefix(int length) {
		return new JsonPath(segments.subList(0, length));
	}

	/**
	 * Whether this path is the given path or lies inside it.
	 */
	public boolean startsWith(JsonPath prefix) {
		return prefix.size() <= size() && segments.subList(0, prefix.size()).equals(prefix.segments);
	}

	private JsonPath append(Segment segment) {
		List<Segment> appended = new ArrayList<>(segments);
		appended.add(segment);
		return new JsonPath(appended);
	}

	@Override
	public String toString() {
		return segments.stream().map(Segment::toString).collect(Collectors.joining("/"));
	}

}
