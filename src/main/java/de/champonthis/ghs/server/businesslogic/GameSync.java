package de.champonthis.ghs.server.businesslogic;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import de.champonthis.ghs.server.businesslogic.merge.GameMerge;
import de.champonthis.ghs.server.businesslogic.merge.MergeResult;
import de.champonthis.ghs.server.model.GameModel;
import de.champonthis.ghs.server.model.Permissions;
import de.champonthis.ghs.server.socket.model.BuiltOn;

/**
 * Connects the server merge ({@link GameMerge}) to the stored game, behind the switch {@code ghs-server.merge}:
 * finds the game state an update was built on, merges the update into the current game state and stores the
 * result as the next revision. The caller holds the game's lock.
 */
@Component
public class GameSync {

	/**
	 * Why an update was rejected, as the {@code reason} of a {@code rejected} message.
	 */
	public enum Reason {
		/** It changed a collision group that others changed since its base, named in {@code groups}. */
		COLLISION,
		/**
		 * The server lost its record of the client (a restart, or a day without updates), so it can't tell whether
		 * this resend already landed.
		 */
		NOT_CONFIRMED,
		/** It was built on an update of the client's that was rejected: a rejection carries forward. */
		REJECTED_BASE,
		/** The server no longer holds the game state it was built on, and the client didn't send it. */
		UNKNOWN_BASE,
		/** The game code may not make this change, the error in {@code message}. */
		PERMISSION;

		/** The name on the wire, such as {@code not-confirmed}. */
		public String wireName() {
			return name().toLowerCase(Locale.ROOT).replace('_', '-');
		}
	}

	/**
	 * A rejection.
	 *
	 * @param reason  why
	 * @param groups  the collision groups that collided, empty unless {@link Reason#COLLISION}
	 * @param message the permission error, {@code null} unless {@link Reason#PERMISSION}
	 */
	public record Rejection(Reason reason, Set<String> groups, String message) {

		public static Rejection of(Reason reason) {
			return new Rejection(reason, Set.of(), null);
		}
	}

	/** Thrown for an update the server doesn't merge. */
	public static class RejectedException extends Exception {

		private static final long serialVersionUID = 1L;

		private final transient Rejection rejection;

		public RejectedException(Rejection rejection) {
			super(rejection.reason().wireName());
			this.rejection = rejection;
		}

		public Rejection getRejection() {
			return rejection;
		}
	}

	/**
	 * The game state an update was built on.
	 *
	 * @param game     the game state, not changed by the merge
	 * @param revision the server revision it is, or the server revision a client's own update was stored as;
	 *                 only used to find the changes merged in since
	 */
	public record Base(JsonObject game, long revision) {
	}

	/**
	 * A merged update.
	 *
	 * @param game             the merged game state, stored as the next revision
	 * @param previousRevision the revision of the game state it was merged into
	 * @param changedGroups    the collision groups the update changed
	 */
	public record Merged(JsonObject game, long previousRevision, Set<String> changedGroups) {

		public long revision() {
			return game.get("revision").getAsLong();
		}
	}

	private final boolean enabled;
	private final Manager manager;
	private final RevisionHistory revisionHistory;
	private final ClientUpdates clientUpdates;
	private final Gson gson;

	public GameSync(
			@Value("${ghs-server.merge:false}") boolean enabled,
			Manager manager,
			RevisionHistory revisionHistory,
			ClientUpdates clientUpdates,
			Gson gson) {
		this.enabled = enabled;
		this.manager = manager;
		this.revisionHistory = revisionHistory;
		this.clientUpdates = clientUpdates;
		this.gson = gson;
	}

	/** Whether the switch is on. Off, the server handles updates as before the merge. */
	public boolean isEnabled() {
		return enabled;
	}

	/** The stored game as a JSON tree, a new one on each call. */
	public JsonObject current(long gameId) {
		return manager.getGameJson(gameId);
	}

	/**
	 * Finds the game state an update was built on.
	 *
	 * @param client   the client's id, {@code null} if it sent none
	 * @param builtOn  what the update names as its base, {@code null} if nothing
	 * @param sentBase the game state the client sent as the base, for a base the server may have pruned or lost,
	 *                 {@code null} if none
	 * @param guess    the base to assume if the update names none, {@code null} for the current game state
	 * @param current  the current game state
	 */
	public Base base(long gameId, String client, BuiltOn builtOn, JsonObject sentBase, Base guess, JsonObject current)
			throws RejectedException {
		if (builtOn == null) {
			return guess != null ? guess : new Base(current, revision(current));
		}
		if (builtOn.kind() == BuiltOn.Kind.REV) {
			JsonObject game = revisionHistory.gameAt(gameId, builtOn.number()).orElse(null);
			if (game == null && builtOn.number() == revision(current)) {
				game = current;
			}
			if (game != null) {
				return new Base(game, builtOn.number());
			}
		} else if (client != null) {
			ClientUpdates.Lookup update = clientUpdates.lookup(gameId, client, builtOn.number());
			if (update instanceof ClientUpdates.Rejected) {
				throw new RejectedException(Rejection.of(Reason.REJECTED_BASE));
			} else if (update instanceof ClientUpdates.Accepted accepted) {
				return new Base(accepted.game(), accepted.revision());
			}
		}
		if (sentBase != null) {
			return new Base(sentBase, revision(sentBase));
		}
		throw new RejectedException(Rejection.of(Reason.UNKNOWN_BASE));
	}

	/**
	 * The base guessed for an update of a client that names none. Clients number an update one past the revision
	 * of the game they built it on, their own last update or the last game state they applied, so the update's
	 * revision picks among what the session sent and was sent: its own last update if that had the revision
	 * before, else the stored revision before if the session was sent it (or the update's own revision, for an
	 * update that didn't count up), else the last of both, as the design's
	 * compatibility rule says. When a game state crossed the update on its way to the client, the revision tells
	 * the server that the client hadn't applied it yet.
	 *
	 * @param updateRevision    the update's revision
	 * @param ownUpdate         the session's last merged update, {@code null} if none
	 * @param ownUpdateRevision the revision the session gave that update
	 * @param latest            the last game state sent to the session, or its own last update if it sent one since,
	 *                          {@code null} if neither
	 * @return the base, {@code null} for the current game state
	 */
	public Base guess(long gameId, long updateRevision, Base ownUpdate, long ownUpdateRevision, Base latest) {
		if (ownUpdate != null && ownUpdateRevision == updateRevision - 1) {
			return ownUpdate;
		}
		if (latest != null && updateRevision - 1 <= latest.revision()) {
			JsonObject sent = revisionHistory.gameAt(gameId, updateRevision - 1).orElse(null);
			if (sent != null) {
				return new Base(sent, updateRevision - 1);
			}
			// an update that kept the revision of the game it was built on
			sent = updateRevision <= latest.revision() ? revisionHistory.gameAt(gameId, updateRevision).orElse(null)
					: null;
			if (sent != null) {
				return new Base(sent, updateRevision);
			}
		}
		return latest;
	}

	/**
	 * Merges an update into the current game state and stores the result as the next revision.
	 *
	 * @param permissions the restrictions of the game code, {@code null} for none; checked on the update's change
	 * @param base        the game state the update was built on
	 * @param update      the update's game state, its display state of characters the code may not change is set
	 *                    back to the base's
	 * @param current     the current game state, not changed
	 * @param label       the update's {@code undoinfo}, kept with the revision, {@code null} for none
	 * @throws RejectedException if the code may not make the change, or it collided with changes since its base
	 */
	public Merged merge(long gameId, Permissions permissions, Base base, JsonObject update, JsonObject current,
			JsonElement label) throws RejectedException {
		if (permissions != null) {
			String error = PermissionChecks.checkChange(permissions, base.game(), update, gson);
			if (error != null) {
				throw new RejectedException(new Rejection(Reason.PERMISSION, Set.of(), error));
			}
		}

		MergeResult result = GameMerge.merge(base.game(), update, current);
		if (result instanceof MergeResult.Rejected rejected) {
			throw new RejectedException(new Rejection(Reason.COLLISION, rejected.collidedGroups(), null));
		}
		MergeResult.Merged merged = (MergeResult.Merged) result;
		JsonObject game = merged.game();

		long previousRevision = revision(current);
		game.addProperty("revision", previousRevision + 1);
		game.addProperty("revisionOffset", revisionOffset(base.game(), update, current));
		game.addProperty("server", false);
		game.remove("serverPing");

		// stored games must stay readable as the server's model, as they were before the merge
		gson.toJson(gson.fromJson(game, GameModel.class));

		manager.setGameJson(gameId, game, label);
		return new Merged(game, previousRevision, merged.changedGroups());
	}

	/**
	 * The label to send a client without merge support whose update was merged with others' changes: the
	 * {@code undoinfo} of the latest change merged in since its base, {@code null} if none is known.
	 */
	public JsonElement mergedInLabel(long gameId, Base base, Merged merged) {
		List<JsonElement> labels = revisionHistory.labels(gameId, base.revision(), merged.previousRevision());
		return labels.isEmpty() ? null : labels.get(labels.size() - 1);
	}

	/** Records a client's update as merged, so later updates built on it find their base. */
	public void accepted(long gameId, String client, long seq, JsonObject update, Merged merged) {
		clientUpdates.accept(gameId, client, seq, update, merged.revision());
	}

	/** Records a client's update as rejected, or failed, until it is merged. */
	public void rejected(long gameId, String client, long seq) {
		clientUpdates.reject(gameId, client, seq);
	}

	/**
	 * The revision offset merges as an amount: clients count undos (+2) and automatic changes (+1) in it, and
	 * their effective revision, revision minus offset, should move as their change moved it.
	 */
	private static long revisionOffset(JsonObject base, JsonObject update, JsonObject current) {
		return number(current.get("revisionOffset")) + number(update.get("revisionOffset"))
				- number(base.get("revisionOffset"));
	}

	private static long revision(JsonObject game) {
		return number(game.get("revision"));
	}

	private static long number(JsonElement element) {
		return element instanceof JsonPrimitive primitive && primitive.isNumber() ? primitive.getAsLong() : 0;
	}

}
