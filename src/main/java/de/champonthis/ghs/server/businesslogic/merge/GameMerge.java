package de.champonthis.ghs.server.businesslogic.merge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import de.champonthis.ghs.server.businesslogic.merge.CollisionGroups.Rule;
import de.champonthis.ghs.server.businesslogic.merge.CollisionGroups.Touch;

/**
 * The server merge of the Multi-User Resilience design, as a pure function of JSON trees, so fields the server
 * doesn't model survive. The update's change is its diff against its base, what others changed meanwhile is the
 * current game state's diff against the same base. If both changed the same collision group
 * ({@link CollisionGroups}) the update is rejected, else its change is applied to the current game state.
 */
public final class GameMerge {

	private static final Set<String> COUNTER_AMOUNTS = Set.of("total", "killed");

	/**
	 * A claim on everything at or inside a path, made by a removal: a change there on the other side collides.
	 *
	 * @param prefix the path claimed
	 * @param group  the group named when the claim collides, {@code null} to name the group of the change it
	 *               collides with
	 */
	private record Claim(JsonPath prefix, String group) {
	}

	private GameMerge() {
	}

	/**
	 * Merges an update into the current game state. Nothing passed in is changed.
	 *
	 * @param base    the game state the update was built on
	 * @param update  the update's game state
	 * @param current the server's current game state
	 * @return the merged game state and the groups the update changed, or a rejection naming the groups that
	 *         collided
	 */
	public static MergeResult merge(JsonObject base, JsonObject update, JsonObject current) {
		List<Touch> updateTouches = touches(base, update);
		List<Touch> currentTouches = touches(base, current);

		Set<String> collided = collisions(updateTouches, claims(base, update, updateTouches), currentTouches,
				claims(base, current, currentTouches));
		if (!collided.isEmpty()) {
			return new MergeResult.Rejected(collided);
		}

		JsonObject merged = current.deepCopy();
		Set<JsonPath> copies = new LinkedHashSet<>();
		Set<JsonPath> counterRows = new LinkedHashSet<>();
		List<JsonPath> reorders = new ArrayList<>();
		Set<String> changedGroups = new LinkedHashSet<>();
		for (Touch touch : updateTouches) {
			changedGroups.add(touch.group());
			if (touch.change().kind() == Change.Kind.REORDERED) {
				reorders.add(touch.change().path());
			} else if (touch.rule() == Rule.COUNTER) {
				counterRows.add(touch.copyPath());
			} else {
				copies.add(touch.copyPath());
			}
		}
		for (JsonPath path : copies) {
			copy(update, merged, path);
		}
		for (JsonPath row : counterRows) {
			mergeCounter(base, update, merged, row);
		}
		// after the copies, which add and remove the update's figures
		for (JsonPath list : reorders) {
			reorder(update, merged, list);
		}
		// seed is taken from the latest update that advanced it
		JsonElement seed = JsonDiff.absentIfNull(update.get("seed"));
		if (!Objects.equals(seed, JsonDiff.absentIfNull(base.get("seed")))) {
			JsonTrees.set(merged, JsonPath.parse("seed"), seed != null ? seed.deepCopy() : null, null);
		}
		return new MergeResult.Merged(merged, changedGroups);
	}

	private static List<Touch> touches(JsonObject base, JsonObject other) {
		return JsonDiff.diff(base, other, CollisionGroups.BOOKKEEPING).stream()
				.map(change -> CollisionGroups.groupOf(change, base, other)).toList();
	}

	private static List<Claim> claims(JsonObject base, JsonObject other, List<Touch> touches) {
		List<Claim> claims = new ArrayList<>();
		for (Touch touch : touches) {
			JsonPath path = touch.change().path();
			if (touch.change().kind() == Change.Kind.REMOVED) {
				if (touch.rule() == Rule.PRESENCE && isDead(JsonTrees.get(base, path))) {
					// removing a dead standee lands even if someone marked conditions on it meanwhile, but not if
					// someone healed it or undid the kill
					claims.add(new Claim(path.field("health"), touch.group()));
					claims.add(new Claim(path.field("dead"), touch.group()));
				} else {
					claims.add(new Claim(path, touch.group()));
				}
			} else if (touch.change().kind() == Change.Kind.CHANGED && ListMatching.at(path).isPresent()) {
				// a list matched by identity that could only be compared whole
				claims.add(new Claim(path, touch.group()));
			}
		}

		// switching the current party changes every party field and every twin at once
		String baseParty = CollisionGroups.currentPartyId(base, base);
		String otherParty = CollisionGroups.currentPartyId(other, other);
		if (baseParty != null && otherParty != null && !baseParty.equals(otherParty)) {
			claims.add(new Claim(JsonPath.parse("party"), "value:party/id"));
			claims.add(new Claim(JsonPath.parse("parties"), "value:party/id"));
			for (String twin : CollisionGroups.PARTY_TWINS) {
				claims.add(new Claim(JsonPath.parse(twin), "value:party/id"));
			}
		}

		// emptying the counters, as a scenario reset does, claims every row
		JsonElement baseCounters = JsonTrees.get(base, JsonPath.parse("entitiesCounter"));
		JsonElement otherCounters = JsonTrees.get(other, JsonPath.parse("entitiesCounter"));
		if (baseCounters != null && baseCounters.isJsonArray() && !baseCounters.getAsJsonArray().isEmpty()
				&& (otherCounters == null || otherCounters.isJsonArray() && otherCounters.getAsJsonArray().isEmpty())) {
			claims.add(new Claim(JsonPath.parse("entitiesCounter"), null));
		}
		return claims;
	}

	// the update's groups that collided, in the order of its changes
	private static Set<String> collisions(List<Touch> updateTouches, List<Claim> updateClaims,
			List<Touch> currentTouches, List<Claim> currentClaims) {
		Set<String> currentGroups = new LinkedHashSet<>();
		for (Touch touch : currentTouches) {
			if (touch.rule() != Rule.COUNTER) {
				currentGroups.add(touch.group());
			}
		}
		Set<String> collided = new LinkedHashSet<>();
		for (Touch touch : updateTouches) {
			if (touch.rule() != Rule.COUNTER && currentGroups.contains(touch.group())) {
				collided.add(touch.group());
			}
			for (Claim claim : currentClaims) {
				if (touch.change().path().startsWith(claim.prefix())) {
					collided.add(touch.group());
				}
			}
		}
		for (Claim claim : updateClaims) {
			for (Touch touch : currentTouches) {
				if (touch.change().path().startsWith(claim.prefix())) {
					collided.add(claim.group() != null ? claim.group() : touch.group());
				}
			}
		}
		return collided;
	}

	// copies the update's value at the path, taken whole, or removes it if the update has none
	private static void copy(JsonObject update, JsonObject merged, JsonPath path) {
		JsonElement value = JsonTrees.get(update, path);
		JsonElement order = path.last() instanceof JsonPath.Entry ? JsonTrees.get(update, path.parent()) : null;
		JsonTrees.set(merged, path, value != null ? value.deepCopy() : null, order);
		// a removed key can leave an empty object the update doesn't have at all, as the party's loot
		for (JsonPath parent = path.parent(); value == null && parent.size() > 0
				&& parent.last() instanceof JsonPath.Field; parent = parent.parent()) {
			JsonElement left = JsonTrees.get(merged, parent);
			if (left == null || !left.isJsonObject() || !left.getAsJsonObject().isEmpty()
					|| JsonTrees.get(update, parent) != null) {
				break;
			}
			JsonTrees.set(merged, parent, null, null);
		}
	}

	// adds the update's difference in a counter row's amounts to the current numbers
	private static void mergeCounter(JsonObject base, JsonObject update, JsonObject merged, JsonPath row) {
		JsonElement updateRow = JsonTrees.get(update, row);
		if (updateRow == null || !updateRow.isJsonObject()) {
			JsonTrees.set(merged, row, updateRow != null ? updateRow.deepCopy() : null, null);
			return;
		}
		JsonObject baseRow = asObject(JsonTrees.get(base, row));
		JsonObject currentRow = asObject(JsonTrees.get(merged, row));
		JsonObject result = currentRow != null ? currentRow.deepCopy() : updateRow.getAsJsonObject().deepCopy();
		for (String key : updateRow.getAsJsonObject().keySet()) {
			JsonElement value = updateRow.getAsJsonObject().get(key);
			if (COUNTER_AMOUNTS.contains(key)) {
				result.add(key, new JsonPrimitive(amount(currentRow, key) + amount(value) - amount(baseRow, key)));
			} else if (!Objects.equals(JsonDiff.absentIfNull(value),
					baseRow != null ? JsonDiff.absentIfNull(baseRow.get(key)) : null)) {
				result.add(key, value.deepCopy());
			}
		}
		JsonTrees.set(merged, row, result, JsonTrees.get(update, row.parent()));
	}

	// gives the entries of the merged list that the update also has the update's relative order
	private static void reorder(JsonObject update, JsonObject merged, JsonPath path) {
		ListMatching.MatchedList list = ListMatching.at(path).orElseThrow();
		JsonElement wantedElement = JsonTrees.get(update, path);
		JsonElement mergedElement = JsonTrees.get(merged, path);
		if (wantedElement == null || mergedElement == null || !wantedElement.isJsonArray()
				|| !mergedElement.isJsonArray()) {
			return;
		}
		JsonArray wanted = wantedElement.getAsJsonArray();
		JsonArray entries = mergedElement.getAsJsonArray();
		List<Integer> slots = new ArrayList<>();
		List<JsonElement> inWantedOrder = new ArrayList<>();
		for (JsonElement entry : wanted) {
			int index = ListMatching.indexOf(list, entries, list.key().apply(entry));
			if (index >= 0) {
				slots.add(index);
				inWantedOrder.add(entries.get(index));
			}
		}
		slots.sort(null);
		for (int i = 0; i < slots.size(); i++) {
			entries.set(slots.get(i), inWantedOrder.get(i));
		}
	}

	private static boolean isDead(JsonElement entry) {
		if (entry == null || !entry.isJsonObject()) {
			return false;
		}
		JsonElement dead = entry.getAsJsonObject().get("dead");
		return dead instanceof JsonPrimitive primitive && primitive.isBoolean() && primitive.getAsBoolean();
	}

	private static JsonObject asObject(JsonElement element) {
		return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
	}

	private static long amount(JsonObject row, String key) {
		return row != null ? amount(row.get(key)) : 0;
	}

	private static long amount(JsonElement value) {
		if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
			return 0;
		}
		return value.getAsLong();
	}

}
