package de.champonthis.ghs.server.socket.model;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import de.champonthis.ghs.server.businesslogic.GameSync;
import de.champonthis.ghs.server.businesslogic.Manager;

/**
 * An undo or redo by revision, the fields of a {@code game-undo} or {@code game-redo} that name what it reverts:
 * {@code revert}, the revision or revisions to revert ({@code 42}, or {@code [44, 43]}), and optionally
 * {@code snapshots}, the client's game states around revisions the server may have pruned
 * ({@code [{"revision": 42, "before": {...}, "after": {...}}]}).
 *
 * @param revisions the revisions to revert, newest first, without repeats
 * @param snapshots the game states sent from before and after a revision, by revision
 */
public record RevertRequest(List<Long> revisions, Map<Long, GameSync.Snapshots> snapshots) {

	// revisions reverted by one undo, far beyond any client's undo depth
	public static final int MAX_REVISIONS = 1024;

	/**
	 * Reads the fields of a message, {@code null} if it names no revision to revert. Throws an
	 * {@link IllegalArgumentException} with the error for the client if a field is invalid.
	 */
	public static RevertRequest parse(JsonObject message) {
		JsonElement revertElement = message.get("revert");
		if (revertElement == null || revertElement.isJsonNull()) {
			return null;
		}
		TreeSet<Long> revisions = new TreeSet<>(Comparator.reverseOrder());
		if (revertElement.isJsonArray()) {
			JsonArray array = revertElement.getAsJsonArray();
			if (array.isEmpty() || array.size() > MAX_REVISIONS) {
				throw new IllegalArgumentException("invalid 'revert'");
			}
			for (JsonElement element : array) {
				revisions.add(parseRevision(element, "revert"));
			}
		} else {
			revisions.add(parseRevision(revertElement, "revert"));
		}

		Map<Long, GameSync.Snapshots> snapshots = new HashMap<>();
		JsonElement snapshotsElement = message.get("snapshots");
		if (snapshotsElement != null && !snapshotsElement.isJsonNull()) {
			if (!snapshotsElement.isJsonArray() || snapshotsElement.getAsJsonArray().size() > MAX_REVISIONS) {
				throw new IllegalArgumentException("invalid 'snapshots'");
			}
			for (JsonElement element : snapshotsElement.getAsJsonArray()) {
				JsonObject snapshot = element.isJsonObject() ? element.getAsJsonObject() : null;
				if (snapshot == null || snapshot.get("revision") == null || !isObject(snapshot.get("before"))
						|| !isObject(snapshot.get("after"))) {
					throw new IllegalArgumentException("invalid 'snapshots'");
				}
				snapshots.put(parseRevision(snapshot.get("revision"), "snapshots"), new GameSync.Snapshots(
						snapshot.getAsJsonObject("before"), snapshot.getAsJsonObject("after")));
			}
		}
		return new RevertRequest(new ArrayList<>(revisions), snapshots);
	}

	private static long parseRevision(JsonElement element, String field) {
		if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
			try {
				long revision = new BigDecimal(element.getAsString()).longValueExact();
				if (Manager.validRevision(revision)) {
					return revision;
				}
			} catch (ArithmeticException | NumberFormatException e) {
				// not an integer, or out of range
			}
		}
		throw new IllegalArgumentException("invalid '" + field + "'");
	}

	private static boolean isObject(JsonElement element) {
		return element != null && element.isJsonObject();
	}

}
