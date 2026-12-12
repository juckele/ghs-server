package de.champonthis.ghs.server.businesslogic.merge;

import java.util.Set;

import com.google.gson.JsonObject;

/**
 * What {@link GameMerge#merge} made of an update.
 */
public sealed interface MergeResult permits MergeResult.Merged, MergeResult.Rejected {

	/**
	 * The update's change applied to the current game state.
	 *
	 * @param game          the merged game state, a new tree; its bookkeeping fields are the current game state's,
	 *                      except {@code seed}
	 * @param changedGroups the collision groups the update changed, in the order of its changes, empty if the
	 *                      update changed nothing
	 */
	record Merged(JsonObject game, Set<String> changedGroups) implements MergeResult {
	}

	/**
	 * The update collided with changes made since its base.
	 *
	 * @param collidedGroups the update's collision groups that collided, in the order of its changes
	 */
	record Rejected(Set<String> collidedGroups) implements MergeResult {
	}

}
