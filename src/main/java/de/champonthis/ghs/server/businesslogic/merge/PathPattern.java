package de.champonthis.ghs.server.businesslogic.merge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A pattern for {@link JsonPath}s, segments separated by {@code /}:
 * <ul>
 * <li>{@code name}, the field {@code name}</li>
 * <li>{@code {var}}, any entry of a list matched by identity, binding {@code var} to the entry's name</li>
 * <li>{@code <var>}, any field, binding {@code var} to the field's name</li>
 * <li>{@code **}, only last, any number of further fields, none included. It never crosses a list entry, so
 * {@code characters/{figure}/<field>/**} covers a character's progress but not its summons.</li>
 * </ul>
 */
public final class PathPattern {

	private sealed interface Token permits Literal, AnyEntry, AnyField, Rest {
	}

	private record Literal(String name) implements Token {
	}

	private record AnyEntry(String var) implements Token {
	}

	private record AnyField(String var) implements Token {
	}

	private record Rest() implements Token {
	}

	/**
	 * A match: the bound names and how many segments the pattern matched before {@code **}.
	 */
	public record Match(Map<String, String> bindings, int length) {

		public String get(String var) {
			return bindings.get(var);
		}

	}

	private final String source;
	private final List<Token> tokens;

	private PathPattern(String source, List<Token> tokens) {
		this.source = source;
		this.tokens = tokens;
	}

	public static PathPattern of(String pattern) {
		List<Token> tokens = new ArrayList<>();
		String[] parts = pattern.split("/");
		for (int i = 0; i < parts.length; i++) {
			String part = parts[i];
			if (part.equals("**")) {
				if (i != parts.length - 1) {
					throw new IllegalArgumentException("'**' must be last: " + pattern);
				}
				tokens.add(new Rest());
			} else if (part.startsWith("{") && part.endsWith("}")) {
				tokens.add(new AnyEntry(part.substring(1, part.length() - 1)));
			} else if (part.startsWith("<") && part.endsWith(">")) {
				tokens.add(new AnyField(part.substring(1, part.length() - 1)));
			} else if (part.isEmpty()) {
				throw new IllegalArgumentException("empty segment: " + pattern);
			} else {
				tokens.add(new Literal(part));
			}
		}
		return new PathPattern(pattern, List.copyOf(tokens));
	}

	public Optional<Match> match(JsonPath path) {
		List<JsonPath.Segment> segments = path.segments();
		Map<String, String> bindings = new HashMap<>();
		int i = 0;
		for (Token token : tokens) {
			if (token instanceof Rest) {
				for (int j = i; j < segments.size(); j++) {
					if (!(segments.get(j) instanceof JsonPath.Field)) {
						return Optional.empty();
					}
				}
				return Optional.of(new Match(Map.copyOf(bindings), i));
			}
			if (i >= segments.size()) {
				return Optional.empty();
			}
			JsonPath.Segment segment = segments.get(i++);
			if (token instanceof Literal literal) {
				if (!(segment instanceof JsonPath.Field field) || !field.name().equals(literal.name())) {
					return Optional.empty();
				}
			} else if (token instanceof AnyField anyField) {
				if (!(segment instanceof JsonPath.Field field)) {
					return Optional.empty();
				}
				bindings.put(anyField.var(), field.name());
			} else if (token instanceof AnyEntry anyEntry) {
				if (!(segment instanceof JsonPath.Entry entry)) {
					return Optional.empty();
				}
				bindings.put(anyEntry.var(), entry.name());
			}
		}
		return i == segments.size() ? Optional.of(new Match(Map.copyOf(bindings), i)) : Optional.empty();
	}

	public boolean matches(JsonPath path) {
		return match(path).isPresent();
	}

	@Override
	public String toString() {
		return source;
	}

}
