package de.champonthis.ghs.server.businesslogic.merge;

import java.util.Optional;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Reads and writes game state trees by {@link JsonPath}, finding list entries by identity.
 */
public final class JsonTrees {

	private JsonTrees() {
	}

	/**
	 * The value at the path, or {@code null} if it, or anything on the way to it, is missing or {@code null}.
	 */
	public static JsonElement get(JsonElement root, JsonPath path) {
		JsonElement current = JsonDiff.absentIfNull(root);
		for (int i = 0; i < path.size() && current != null; i++) {
			current = JsonDiff.absentIfNull(child(path.prefix(i), current, path.segments().get(i)));
		}
		return current;
	}

	/**
	 * Sets the value at the path, or removes it if the value is {@code null}. A missing object or list on the way
	 * is created, a missing list entry on the way means the value has nowhere to go: nothing is set and the
	 * result is {@code false}. A new list entry goes after the entry that precedes it in {@code order}, a list
	 * holding the same entries in the order wanted, or before the one that follows it, else last.
	 */
	public static boolean set(JsonObject root, JsonPath path, JsonElement value, JsonElement order) {
		JsonElement current = root;
		for (int i = 0; i < path.size() - 1; i++) {
			JsonPath.Segment segment = path.segments().get(i);
			JsonElement next = JsonDiff.absentIfNull(child(path.prefix(i), current, segment));
			if (next == null) {
				if (segment instanceof JsonPath.Entry || !current.isJsonObject()) {
					return false;
				}
				next = path.segments().get(i + 1) instanceof JsonPath.Entry ? new JsonArray() : new JsonObject();
				current.getAsJsonObject().add(((JsonPath.Field) segment).name(), next);
			}
			current = next;
		}

		JsonPath.Segment last = path.last();
		if (last instanceof JsonPath.Field field) {
			if (!current.isJsonObject()) {
				return false;
			}
			if (value == null) {
				current.getAsJsonObject().remove(field.name());
			} else {
				current.getAsJsonObject().add(field.name(), value);
			}
			return true;
		}

		JsonPath.Entry entry = (JsonPath.Entry) last;
		Optional<ListMatching.MatchedList> list = ListMatching.at(path.parent());
		if (!current.isJsonArray() || list.isEmpty()) {
			return false;
		}
		JsonArray entries = current.getAsJsonArray();
		int index = ListMatching.indexOf(list.get(), entries, entry.key());
		if (value == null) {
			if (index >= 0) {
				entries.remove(index);
			}
		} else if (index >= 0) {
			entries.set(index, value);
		} else {
			insert(list.get(), entries, entry.key(), value, order);
		}
		return true;
	}

	private static void insert(ListMatching.MatchedList list, JsonArray entries, String key, JsonElement value,
			JsonElement order) {
		JsonArray wanted = order != null && order.isJsonArray() ? order.getAsJsonArray() : new JsonArray();
		int at = ListMatching.indexOf(list, wanted, key);
		if (at >= 0) {
			for (int i = at - 1; i >= 0; i--) {
				int before = indexOf(list, entries, wanted.get(i));
				if (before >= 0) {
					insertAt(entries, before + 1, value);
					return;
				}
			}
			for (int i = at + 1; i < wanted.size(); i++) {
				int after = indexOf(list, entries, wanted.get(i));
				if (after >= 0) {
					insertAt(entries, after, value);
					return;
				}
			}
		}
		entries.add(value);
	}

	private static int indexOf(ListMatching.MatchedList list, JsonArray entries, JsonElement entry) {
		String key = entry != null && !entry.isJsonNull() ? list.key().apply(entry) : null;
		return key != null ? ListMatching.indexOf(list, entries, key) : -1;
	}

	private static void insertAt(JsonArray entries, int index, JsonElement value) {
		entries.add(value);
		for (int i = entries.size() - 1; i > index; i--) {
			entries.set(i, entries.get(i - 1));
		}
		entries.set(index, value);
	}

	private static JsonElement child(JsonPath parentPath, JsonElement parent, JsonPath.Segment segment) {
		if (segment instanceof JsonPath.Field field) {
			return parent.isJsonObject() ? parent.getAsJsonObject().get(field.name()) : null;
		}
		JsonPath.Entry entry = (JsonPath.Entry) segment;
		Optional<ListMatching.MatchedList> list = ListMatching.at(parentPath);
		return parent.isJsonArray() && list.isPresent()
				? ListMatching.find(list.get(), parent.getAsJsonArray(), entry.key())
				: null;
	}

}
