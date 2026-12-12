package de.champonthis.ghs.server.businesslogic.merge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * The lists of a game state whose entries are matched by identity, not by position, as in the design's table
 * "Matching list entries". Turn order sorts the figures, so a diff by index would attach an edit to the wrong
 * figure. Every other list is a value, compared whole.
 */
public final class ListMatching {

	/**
	 * A list matched by identity.
	 *
	 * @param pattern the list's path
	 * @param key     an entry's identity, {@code null} if the entry has none
	 * @param name    what collision group names call the entry
	 * @param ordered whether the order of the entries is part of the game state, else only their presence is
	 */
	public record MatchedList(PathPattern pattern, Function<JsonElement, String> key,
			Function<JsonElement, String> name, boolean ordered) {
	}

	// characters, monsters: edition and name, as in figureIdentifier
	private static final Function<JsonElement, String> FIGURE = entry -> {
		String edition = string(entry, "edition");
		String name = string(entry, "name");
		return edition != null && name != null ? edition + "-" + name : null;
	};

	private static final Function<JsonElement, String> UUID = entry -> {
		String uuid = string(entry, "uuid");
		return uuid != null && !uuid.isEmpty() ? uuid : null;
	};

	// objective containers are matched by uuid, but named like in figures, as figureIdentifier does
	private static final Function<JsonElement, String> OBJECTIVE_CONTAINER_NAME = entry -> {
		String uuid = UUID.apply(entry);
		return uuid != null ? (isTrue(entry, "escort") ? "escort-" : "objective-") + uuid : null;
	};

	private static final Function<JsonElement, String> STANDEE_NUMBER = entry -> number(entry, "number");

	private static final Function<JsonElement, String> CONDITION_NAME = entry -> string(entry, "name");

	private static final Function<JsonElement, String> ELEMENT_TYPE = entry -> string(entry, "type");

	private static final Function<JsonElement, String> PARTY_ID = entry -> number(entry, "id");

	private static final Function<JsonElement, String> FIGURE_ID = entry -> entry.isJsonPrimitive()
			&& entry.getAsJsonPrimitive().isString() ? entry.getAsString() : null;

	// a counter row's identifier: type, edition and name, then marker and tags if it has them
	private static final Function<JsonElement, String> COUNTER_IDENTIFIER = entry -> {
		if (!entry.isJsonObject() || !entry.getAsJsonObject().has("identifier")
				|| !entry.getAsJsonObject().get("identifier").isJsonObject()) {
			return null;
		}
		JsonObject identifier = entry.getAsJsonObject().getAsJsonObject("identifier");
		String name = scalar(identifier.get("name"));
		if (name == null) {
			return null;
		}
		StringBuilder key = new StringBuilder();
		key.append(orEmpty(string(identifier, "type"))).append('/').append(orEmpty(string(identifier, "edition")))
				.append('-').append(name);
		String marker = string(identifier, "marker");
		if (marker != null && !marker.isEmpty()) {
			key.append('/').append(marker);
		}
		JsonElement tags = identifier.get("tags");
		if (tags != null && tags.isJsonArray() && !tags.getAsJsonArray().isEmpty()) {
			List<String> names = new ArrayList<>();
			tags.getAsJsonArray().forEach(tag -> names.add(scalar(tag)));
			key.append('[').append(String.join(",", names)).append(']');
		}
		return key.toString();
	};

	/**
	 * The design's table, with the lists it implies: the elements (by type, as {@code element:<type>} names
	 * them), the counter rows (by identifier, as {@code counter:<identifier>}), the parties (by id, as
	 * {@code presence:parties/<id>}), the conditions on objective entities, and {@code figures} itself, whose order
	 * is the turn order.
	 */
	public static final List<MatchedList> LISTS = List.of(
			list("figures", FIGURE_ID, FIGURE_ID, true),
			list("characters", FIGURE, FIGURE, false),
			list("monsters", FIGURE, FIGURE, false),
			list("monsters/{figure}/entities", STANDEE_NUMBER, STANDEE_NUMBER, false),
			list("characters/{figure}/summons", UUID, UUID, false),
			list("objectiveContainers", UUID, OBJECTIVE_CONTAINER_NAME, false),
			list("objectiveContainers/{figure}/entities", UUID, UUID, false),
			list("characters/{figure}/entityConditions", CONDITION_NAME, CONDITION_NAME, false),
			list("monsters/{figure}/entities/{entity}/entityConditions", CONDITION_NAME, CONDITION_NAME, false),
			list("characters/{figure}/summons/{entity}/entityConditions", CONDITION_NAME, CONDITION_NAME, false),
			list("objectiveContainers/{figure}/entities/{entity}/entityConditions", CONDITION_NAME, CONDITION_NAME,
					false),
			list("elementBoard", ELEMENT_TYPE, ELEMENT_TYPE, false),
			list("entitiesCounter", COUNTER_IDENTIFIER, COUNTER_IDENTIFIER, false),
			list("parties", PARTY_ID, PARTY_ID, false));

	private ListMatching() {
	}

	/**
	 * The matched list at the path, if the path is one.
	 */
	public static Optional<MatchedList> at(JsonPath path) {
		return LISTS.stream().filter(list -> list.pattern().matches(path)).findFirst();
	}

	/**
	 * Whether every entry of the list has a key and no two share one, so the list can be matched by identity.
	 */
	public static boolean matchable(MatchedList list, JsonArray entries) {
		Set<String> keys = new HashSet<>();
		for (JsonElement entry : entries) {
			String key = entry != null && !entry.isJsonNull() ? list.key().apply(entry) : null;
			if (key == null || !keys.add(key)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The entry with the key, or {@code null}.
	 */
	public static JsonElement find(MatchedList list, JsonArray entries, String key) {
		int index = indexOf(list, entries, key);
		return index >= 0 ? entries.get(index) : null;
	}

	/**
	 * The index of the entry with the key, or -1.
	 */
	public static int indexOf(MatchedList list, JsonArray entries, String key) {
		for (int i = 0; i < entries.size(); i++) {
			JsonElement entry = entries.get(i);
			if (entry != null && !entry.isJsonNull() && key.equals(list.key().apply(entry))) {
				return i;
			}
		}
		return -1;
	}

	private static MatchedList list(String pattern, Function<JsonElement, String> key,
			Function<JsonElement, String> name, boolean ordered) {
		return new MatchedList(PathPattern.of(pattern), key, name, ordered);
	}

	private static String string(JsonElement entry, String field) {
		if (!entry.isJsonObject()) {
			return null;
		}
		JsonElement value = entry.getAsJsonObject().get(field);
		return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
				? value.getAsString()
				: null;
	}

	private static String number(JsonElement entry, String field) {
		if (!entry.isJsonObject()) {
			return null;
		}
		JsonElement value = entry.getAsJsonObject().get(field);
		if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
			return null;
		}
		try {
			return value.getAsBigDecimal().stripTrailingZeros().toPlainString();
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String scalar(JsonElement value) {
		return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
	}

	private static boolean isTrue(JsonElement entry, String field) {
		if (!entry.isJsonObject()) {
			return false;
		}
		JsonElement value = entry.getAsJsonObject().get(field);
		return value instanceof JsonPrimitive primitive && primitive.isBoolean() && primitive.getAsBoolean();
	}

	private static String orEmpty(String value) {
		return value != null ? value : "";
	}

}
