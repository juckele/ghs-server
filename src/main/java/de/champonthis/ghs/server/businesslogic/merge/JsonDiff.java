package de.champonthis.ghs.server.businesslogic.merge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Diffs two game states as JSON trees, so fields the server doesn't model are diffed too. Objects are compared
 * field by field, lists in {@link ListMatching} entry by entry, matched by identity, and every other list and
 * value whole. A missing field, {@code null} and an empty object are the same; a missing list matched by
 * identity is an empty one.
 */
public final class JsonDiff {

	private JsonDiff() {
	}

	/**
	 * The changes that turn {@code base} into {@code other}, base's order first.
	 *
	 * @param ignoredRootFields top-level fields that are never diffed
	 */
	public static List<Change> diff(JsonObject base, JsonObject other, Set<String> ignoredRootFields) {
		List<Change> changes = new ArrayList<>();
		diffObjects(JsonPath.ROOT, base, other, ignoredRootFields, changes);
		return changes;
	}

	private static void diff(JsonPath path, JsonElement base, JsonElement other, List<Change> changes) {
		base = absentIfNull(base);
		other = absentIfNull(other);

		Optional<ListMatching.MatchedList> list = ListMatching.at(path);
		if (list.isPresent() && isArrayOrAbsent(base) && isArrayOrAbsent(other)) {
			JsonArray baseEntries = base != null ? base.getAsJsonArray() : new JsonArray();
			JsonArray otherEntries = other != null ? other.getAsJsonArray() : new JsonArray();
			if (ListMatching.matchable(list.get(), baseEntries) && ListMatching.matchable(list.get(), otherEntries)) {
				diffList(path, list.get(), baseEntries, otherEntries, changes);
			} else if (!baseEntries.equals(otherEntries)) {
				// entries without an identity, or two with the same: the list can only be compared whole
				changes.add(new Change(path, Change.Kind.CHANGED));
			}
			return;
		}

		if (isObjectOrAbsent(base) && isObjectOrAbsent(other) && (base != null || other != null)) {
			diffObjects(path, base != null ? base.getAsJsonObject() : new JsonObject(),
					other != null ? other.getAsJsonObject() : new JsonObject(), Set.of(), changes);
			return;
		}

		if (!Objects.equals(base, other)) {
			changes.add(new Change(path, Change.Kind.CHANGED));
		}
	}

	private static void diffObjects(JsonPath path, JsonObject base, JsonObject other, Set<String> ignored,
			List<Change> changes) {
		Set<String> keys = new LinkedHashSet<>(base.keySet());
		keys.addAll(other.keySet());
		for (String key : keys) {
			if (!ignored.contains(key)) {
				diff(path.field(key), base.get(key), other.get(key), changes);
			}
		}
	}

	private static void diffList(JsonPath path, ListMatching.MatchedList list, JsonArray base, JsonArray other,
			List<Change> changes) {
		if (list.ordered() && reordered(list, base, other)) {
			changes.add(new Change(path, Change.Kind.REORDERED));
		}
		for (JsonElement baseEntry : base) {
			String key = list.key().apply(baseEntry);
			JsonPath entryPath = path.entry(key, name(list, baseEntry, key));
			JsonElement otherEntry = ListMatching.find(list, other, key);
			if (otherEntry == null) {
				changes.add(new Change(entryPath, Change.Kind.REMOVED));
			} else {
				diff(entryPath, baseEntry, otherEntry, changes);
			}
		}
		for (JsonElement otherEntry : other) {
			String key = list.key().apply(otherEntry);
			if (ListMatching.find(list, base, key) == null) {
				changes.add(new Change(path.entry(key, name(list, otherEntry, key)), Change.Kind.ADDED));
			}
		}
	}

	// whether the entries in both lists appear in a different relative order
	private static boolean reordered(ListMatching.MatchedList list, JsonArray base, JsonArray other) {
		List<String> baseOrder = new ArrayList<>();
		for (JsonElement entry : base) {
			String key = list.key().apply(entry);
			if (ListMatching.find(list, other, key) != null) {
				baseOrder.add(key);
			}
		}
		List<String> otherOrder = new ArrayList<>();
		for (JsonElement entry : other) {
			String key = list.key().apply(entry);
			if (ListMatching.find(list, base, key) != null) {
				otherOrder.add(key);
			}
		}
		return !baseOrder.equals(otherOrder);
	}

	private static String name(ListMatching.MatchedList list, JsonElement entry, String key) {
		String name = list.name().apply(entry);
		return name != null ? name : key;
	}

	static JsonElement absentIfNull(JsonElement element) {
		return element == null || element.isJsonNull() ? null : element;
	}

	private static boolean isArrayOrAbsent(JsonElement element) {
		return element == null || element.isJsonArray();
	}

	private static boolean isObjectOrAbsent(JsonElement element) {
		return element == null || element.isJsonObject();
	}

}
