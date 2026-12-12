package de.champonthis.ghs.server.businesslogic.merge;

/**
 * One difference between two game states, found by {@link JsonDiff}.
 *
 * @param path where the game states differ
 * @param kind how they differ
 */
public record Change(JsonPath path, Kind kind) {

	public enum Kind {
		/** The value at the path differs. Lists not matched by identity are values, compared whole. */
		CHANGED,
		/** An entry of a list matched by identity is new. */
		ADDED,
		/** An entry of a list matched by identity is gone. */
		REMOVED,
		/**
		 * Entries present in both lists appear in a different relative order, in a list whose order counts
		 * ({@code figures}). Entries added or removed don't change the order.
		 */
		REORDERED
	}

	@Override
	public String toString() {
		return kind.name().toLowerCase() + " " + path;
	}

}
