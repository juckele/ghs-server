package de.champonthis.ghs.server.businesslogic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import de.champonthis.ghs.server.businesslogic.GameSync.Base;
import de.champonthis.ghs.server.businesslogic.GameSync.Merged;
import de.champonthis.ghs.server.businesslogic.GameSync.Reason;
import de.champonthis.ghs.server.businesslogic.GameSync.RejectedException;
import de.champonthis.ghs.server.businesslogic.GameSync.Reverted;
import de.champonthis.ghs.server.businesslogic.GameSync.Snapshots;
import de.champonthis.ghs.server.model.GameModel;
import de.champonthis.ghs.server.model.Permissions;
import de.champonthis.ghs.server.socket.model.BuiltOn;
import de.champonthis.ghs.server.util.GsonConfig;

class GameSyncTests {

	private static final long GAME = 1;

	private final Gson gson = new GsonConfig().gson();
	private final MutableClock clock = new MutableClock();
	private final RevisionHistory history = new RevisionHistory(RevisionHistory.DEFAULT_MAX_REVISIONS,
			Duration.ofSeconds(RevisionHistory.DEFAULT_MAX_SECONDS), clock);
	private final ClientUpdates clientUpdates = new ClientUpdates(RevisionHistory.DEFAULT_MAX_REVISIONS,
			Duration.ofSeconds(RevisionHistory.DEFAULT_MAX_SECONDS), clock);
	// the stored games, the manager's database left out
	private final List<JsonObject> stored = new ArrayList<>();
	private final Manager manager = new Manager(false, gson, null, null, null, history) {
		@Override
		public void setGameJson(long id, JsonObject game, JsonElement label) {
			stored.add(game);
			history.store(id, game.get("revision").getAsLong(), game.toString(), label);
		}
	};
	private final GameSync sync = new GameSync(true, manager, history, clientUpdates, gson);

	private JsonObject game(long revision, int round, int level) {
		GameModel model = new GameModel();
		model.setRevision(revision);
		JsonObject game = gson.toJsonTree(model).getAsJsonObject();
		game.addProperty("round", round);
		game.addProperty("level", level);
		return game;
	}

	private void store(JsonObject game, String... label) {
		JsonArray undoinfo = new JsonArray();
		for (String value : label) {
			undoinfo.add(value);
		}
		history.store(GAME, game.get("revision").getAsLong(), game.toString(), label.length > 0 ? undoinfo : null);
	}

	private static Reason reason(RejectedException e) {
		return e.getRejection().reason();
	}

	@Test
	void aRevisionBaseComesFromTheHistoryOrTheCurrentGame() throws Exception {
		JsonObject seven = game(7, 1, 1);
		store(seven);
		JsonObject current = game(8, 2, 1);
		store(current);
		assertThat(sync.base(GAME, "a", new BuiltOn(BuiltOn.Kind.REV, 7), null, null, current).game())
				.isEqualTo(seven);
		history.prune();
		RevisionHistory empty = new RevisionHistory(64, Duration.ofMinutes(5), clock);
		GameSync restarted = new GameSync(true, manager, empty, clientUpdates, gson);
		assertThat(restarted.base(GAME, "a", new BuiltOn(BuiltOn.Kind.REV, 8), null, null, current).game())
				.as("the current game is its own revision even after a restart").isEqualTo(current);
		assertThatThrownBy(() -> restarted.base(GAME, "a", new BuiltOn(BuiltOn.Kind.REV, 7), null, null, current))
				.isInstanceOfSatisfying(RejectedException.class, e -> assertThat(reason(e)).isEqualTo(Reason.UNKNOWN_BASE));
		assertThat(restarted.base(GAME, "a", new BuiltOn(BuiltOn.Kind.REV, 7), seven, null, current).game())
				.as("unless the client sends it").isEqualTo(seven);
	}

	@Test
	void aSeqBaseIsTheClientsOwnUpdateAndARejectedOneCarriesForward() throws Exception {
		JsonObject current = game(8, 2, 1);
		JsonObject own = game(8, 3, 1);
		clientUpdates.accept(GAME, "a", 1, own, 9);
		clientUpdates.reject(GAME, "a", 2);
		Base base = sync.base(GAME, "a", new BuiltOn(BuiltOn.Kind.SEQ, 1), null, null, current);
		assertThat(base.game()).isEqualTo(own);
		assertThat(base.revision()).isEqualTo(9);
		assertThatThrownBy(() -> sync.base(GAME, "a", new BuiltOn(BuiltOn.Kind.SEQ, 2), own, null, current))
				.as("even with a base sent along")
				.isInstanceOfSatisfying(RejectedException.class, e -> assertThat(reason(e)).isEqualTo(Reason.REJECTED_BASE));
		assertThatThrownBy(() -> sync.base(GAME, "b", new BuiltOn(BuiltOn.Kind.SEQ, 1), null, null, current))
				.isInstanceOfSatisfying(RejectedException.class, e -> assertThat(reason(e)).isEqualTo(Reason.UNKNOWN_BASE));
		assertThatThrownBy(() -> sync.base(GAME, null, new BuiltOn(BuiltOn.Kind.SEQ, 1), null, null, current))
				.isInstanceOf(RejectedException.class);
	}

	@Test
	void withoutBuiltOnTheGuessOrTheCurrentGameIsTheBase() throws Exception {
		JsonObject current = game(8, 2, 1);
		Base guess = new Base(game(7, 1, 1), 7);
		assertThat(sync.base(GAME, null, null, null, guess, current)).isSameAs(guess);
		assertThat(sync.base(GAME, null, null, null, null, current).game()).isEqualTo(current);
	}

	@Test
	void theGuessFollowsTheRevisionTheUpdateCountedFrom() {
		JsonObject six = game(6, 1, 1);
		JsonObject seven = game(7, 2, 1);
		store(six);
		store(seven);
		Base own = new Base(game(6, 1, 5), 7);
		Base latest = new Base(seven, 7);
		// a quick double edit: built on its own last update, which it numbered 6
		assertThat(sync.guess(GAME, 7, own, 6, latest)).isSameAs(own);
		// revision 7 crossed the update on its way: the client built on 6
		assertThat(sync.guess(GAME, 7, null, 0, latest).game()).isEqualTo(six);
		// an update that kept the revision it was built on
		assertThat(sync.guess(GAME, 6, null, 0, latest).game()).isEqualTo(six);
		// nothing fits: the design's rule, the last game sent or own update
		assertThat(sync.guess(GAME, 20, null, 0, latest)).isSameAs(latest);
		assertThat(sync.guess(GAME, 3, null, 0, latest)).isSameAs(latest);
		assertThat(sync.guess(GAME, 7, null, 0, null)).isNull();
	}

	@Test
	void aMergeIsStoredAsTheNextRevision() throws Exception {
		JsonObject base = game(7, 1, 1);
		JsonObject current = game(8, 2, 1);
		JsonArray label = new JsonArray();
		label.add("setLevel");
		Merged merged = sync.merge(GAME, null, new Base(base, 7), game(8, 1, 4), current, label);
		assertThat(merged.revision()).isEqualTo(9);
		assertThat(merged.previousRevision()).isEqualTo(8);
		assertThat(merged.changedGroups()).containsExactly("value:party/level");
		assertThat(merged.game().get("round").getAsInt()).isEqualTo(2);
		assertThat(merged.game().get("level").getAsInt()).isEqualTo(4);
		assertThat(merged.game().get("server").getAsBoolean()).isFalse();
		assertThat(stored).containsExactly(merged.game());
		assertThat(history.labels(GAME, 8, 9)).containsExactly(label);
	}

	@Test
	void aCollisionIsRejectedAndNothingStored() {
		JsonObject base = game(7, 1, 1);
		JsonObject current = game(8, 2, 1);
		assertThatThrownBy(() -> sync.merge(GAME, null, new Base(base, 7), game(8, 3, 1), current, null))
				.isInstanceOfSatisfying(RejectedException.class, e -> {
					assertThat(reason(e)).isEqualTo(Reason.COLLISION);
					assertThat(e.getRejection().groups()).containsExactly("turn");
				});
		assertThat(stored).isEmpty();
	}

	@Test
	void theRevisionOffsetMergesAsAnAmount() throws Exception {
		JsonObject base = game(7, 1, 1);
		JsonObject current = game(8, 2, 1);
		current.addProperty("revisionOffset", 3);
		JsonObject undo = game(8, 1, 1);
		undo.addProperty("level", 2);
		undo.addProperty("revisionOffset", 2);
		Merged merged = sync.merge(GAME, null, new Base(base, 7), undo, current, null);
		assertThat(merged.game().get("revisionOffset").getAsLong()).isEqualTo(5);
	}

	@Test
	void theMergedInLabelIsTheLatestChangeSinceTheBase() throws Exception {
		store(game(7, 1, 1));
		store(game(8, 2, 1), "nextRound");
		store(game(9, 2, 1));
		store(game(10, 3, 1), "nextRound", "again");
		Merged merged = sync.merge(GAME, null, new Base(game(7, 1, 1), 7), game(8, 1, 4), game(10, 3, 1), null);
		JsonArray expected = new JsonArray();
		expected.add("nextRound");
		expected.add("again");
		assertThat(sync.mergedInLabel(GAME, new Base(game(7, 1, 1), 7), merged)).isEqualTo(expected);
		assertThat(sync.mergedInLabel(GAME, new Base(game(10, 3, 1), 10), merged)).isNull();
	}

	@Test
	void theReasonsHaveWireNames() {
		assertThat(Reason.COLLISION.wireName()).isEqualTo("collision");
		assertThat(Reason.NOT_CONFIRMED.wireName()).isEqualTo("not-confirmed");
		assertThat(Reason.REJECTED_BASE.wireName()).isEqualTo("rejected-base");
		assertThat(Reason.UNKNOWN_BASE.wireName()).isEqualTo("unknown-base");
		assertThat(Reason.PERMISSION.wireName()).isEqualTo("permission");
		assertThat(Reason.NOT_A_REVERT.wireName()).isEqualTo("not-a-revert");
	}


	private static JsonArray label(String... info) {
		JsonArray label = new JsonArray();
		for (String value : info) {
			label.add(value);
		}
		return label;
	}

	// revisions 7 to 9: 8 sets the level to 4, 9 starts round 2; returns 9, the current game
	private JsonObject levelThenRound() {
		store(game(7, 1, 1));
		store(game(8, 1, 4), "setLevel", "4");
		JsonObject nine = game(9, 2, 4);
		store(nine, "nextRound");
		return nine;
	}

	private Reverted revert(boolean redo, JsonObject current, Long... revisions) throws RejectedException {
		return sync.revert(GAME, null, redo, List.of(revisions), Map.of(), current);
	}

	private static int field(Reverted reverted, String field) {
		return reverted.merged().game().get(field).getAsInt();
	}

	@Test
	void anUndoRevertsTheRevisionsChangeOnTheCurrentGame() throws Exception {
		Reverted reverted = revert(false, levelThenRound(), 8L);
		Merged merged = reverted.merged();
		assertThat(merged.revision()).isEqualTo(10);
		assertThat(merged.previousRevision()).isEqualTo(9);
		assertThat(merged.changedGroups()).containsExactly("value:party/level");
		assertThat(field(reverted, "level")).isEqualTo(1);
		assertThat(field(reverted, "round")).as("the later change stays").isEqualTo(2);
		assertThat(merged.game().get("server").getAsBoolean()).isFalse();
		assertThat(reverted.revertedBy()).containsExactly(entry(8L, 10L));
		assertThat(reverted.label()).isEqualTo(label("undo", "8"));
		assertThat(stored).containsExactly(merged.game());
		assertThat(history.labels(GAME, 9, 10)).containsExactly(label("undo", "8"));
		assertThat(history.reverts(GAME)).isEqualTo(Map.of(8L, 10L));
	}

	@Test
	void theRevisionOffsetOfARevertIsTheCurrentOne() throws Exception {
		store(game(7, 1, 1));
		JsonObject eight = game(8, 1, 4);
		// a revision made by an undo of a client without merge support, which counts it in the offset
		eight.addProperty("revisionOffset", 2);
		store(eight);
		JsonObject current = game(9, 2, 4);
		current.addProperty("revisionOffset", 2);
		store(current);
		assertThat(revert(false, current, 8L).merged().game().get("revisionOffset").getAsLong()).isEqualTo(2);
	}

	@Test
	void aLaterChangeToTheSameGroupMakesTheRevertCollide() {
		store(game(7, 1, 1));
		store(game(8, 1, 4));
		JsonObject current = game(9, 1, 5);
		store(current);
		assertThatThrownBy(() -> revert(false, current, 8L))
				.isInstanceOfSatisfying(RejectedException.class, e -> {
					assertThat(reason(e)).isEqualTo(Reason.COLLISION);
					assertThat(e.getRejection().groups()).containsExactly("value:party/level");
				});
		assertThat(stored).isEmpty();
		assertThat(history.reverts(GAME)).isEmpty();
	}

	@Test
	void revertingARevertedRevisionChangesNothing() throws Exception {
		Merged first = revert(false, levelThenRound(), 8L).merged();
		Reverted second = revert(false, first.game(), 8L);
		assertThat(second.merged()).isNull();
		assertThat(second.label()).isNull();
		assertThat(second.revertedBy()).as("names the revert that did it").containsExactly(entry(8L, 10L));
		assertThat(stored).hasSize(1);
		assertThat(history.revisions(GAME)).endsWith(10L);
	}

	@Test
	void aRedoRevertsTheRevertAndTheRevisionCanBeUndoneAgain() throws Exception {
		Merged undo = revert(false, levelThenRound(), 8L).merged();
		Reverted redo = revert(true, undo.game(), 10L);
		assertThat(redo.merged().revision()).isEqualTo(11);
		assertThat(field(redo, "level")).isEqualTo(4);
		assertThat(field(redo, "round")).isEqualTo(2);
		assertThat(redo.label()).isEqualTo(label("redo", "10"));
		assertThat(redo.revertedBy()).containsExactly(entry(10L, 11L));

		JsonObject current = redo.merged().game();
		assertThat(revert(true, current, 10L).merged()).as("two players redoing at once redo once").isNull();
		Reverted again = revert(false, current, 8L);
		assertThat(again.merged().revision()).as("8 is back, so undoing it reverts it anew").isEqualTo(12);
		assertThat(field(again, "level")).isEqualTo(1);
		assertThat(again.revertedBy()).containsExactly(entry(8L, 12L));
		assertThat(revert(false, again.merged().game(), 8L).merged()).isNull();
	}

	@Test
	void aRedoOfARevisionThatIsNoRevertIsRejected() {
		JsonObject current = levelThenRound();
		assertThatThrownBy(() -> revert(true, current, 9L)).isInstanceOfSatisfying(RejectedException.class,
				e -> assertThat(reason(e)).isEqualTo(Reason.NOT_A_REVERT));
		assertThat(stored).isEmpty();
	}

	@Test
	void severalStepsRevertNewestFirstAsOneRevision() throws Exception {
		store(game(7, 1, 1));
		store(game(8, 1, 4));
		// 9 changes the level again, so only reverting it first lets 8 revert
		store(game(9, 2, 5));
		JsonObject current = game(10, 2, 5);
		current.addProperty("playerCount", 3);
		store(current);
		Reverted reverted = revert(false, current, 9L, 8L);
		assertThat(reverted.merged().revision()).isEqualTo(11);
		assertThat(field(reverted, "level")).isEqualTo(1);
		assertThat(field(reverted, "round")).isEqualTo(1);
		assertThat(field(reverted, "playerCount")).as("a later change stays").isEqualTo(3);
		assertThat(reverted.label()).isEqualTo(label("undo", "9", "8"));
		assertThat(reverted.revertedBy()).containsExactly(entry(9L, 11L), entry(8L, 11L));
		assertThat(stored).hasSize(1);
	}

	@Test
	void severalStepsLandTogetherOrNotAtAll() {
		store(game(7, 1, 1));
		store(game(8, 1, 4));
		store(game(9, 2, 4));
		// another player changes the level after 8
		JsonObject current = game(10, 2, 5);
		store(current);
		assertThatThrownBy(() -> revert(false, current, 9L, 8L)).isInstanceOfSatisfying(RejectedException.class,
				e -> assertThat(e.getRejection().groups()).containsExactly("value:party/level"));
		assertThat(stored).as("not even 9's revert, which merged").isEmpty();
		assertThat(history.reverts(GAME)).isEmpty();
	}

	@Test
	void undoingBackPastARedoRestoresTheOlderGame() throws Exception {
		Merged undo = revert(false, levelThenRound(), 8L).merged();
		Merged redo = revert(true, undo.game(), 10L).merged();
		// back to 7: the redo, the undo, 9 and 8
		Reverted reverted = revert(false, redo.game(), 11L, 10L, 9L, 8L);
		assertThat(field(reverted, "level")).isEqualTo(1);
		assertThat(field(reverted, "round")).isEqualTo(1);
		assertThat(reverted.revertedBy()).containsExactly(entry(11L, 12L), entry(10L, 12L), entry(9L, 12L),
				entry(8L, 12L));
	}

	@Test
	void prunedRevisionsAreRevertedWithTheClientsSnapshots() throws Exception {
		JsonObject seven = game(7, 1, 1);
		JsonObject eight = game(8, 1, 4);
		JsonObject current = game(9, 2, 4);
		// the server holds only the current game, as after a restart
		store(current);
		assertThatThrownBy(() -> revert(false, current, 8L)).isInstanceOfSatisfying(RejectedException.class,
				e -> assertThat(reason(e)).isEqualTo(Reason.UNKNOWN_BASE));

		Reverted reverted = sync.revert(GAME, null, false, List.of(8L), Map.of(8L, new Snapshots(seven, eight)),
				current);
		assertThat(field(reverted, "level")).isEqualTo(1);
		assertThat(field(reverted, "round")).isEqualTo(2);
		assertThat(reverted.revertedBy()).containsExactly(entry(8L, 10L));
	}

	@Test
	void theServersOwnRevisionsWinOverSnapshots() throws Exception {
		JsonObject current = levelThenRound();
		// snapshots that cover 8 and 9, as a client that skipped 8 has
		Map<Long, Snapshots> snapshots = new HashMap<>();
		snapshots.put(8L, new Snapshots(game(7, 1, 1), current));
		Reverted reverted = sync.revert(GAME, null, false, List.of(8L), snapshots, current);
		assertThat(field(reverted, "round")).isEqualTo(2);

		// without the server's, a client's snapshots that cover several revisions revert them together
		GameSync restarted = new GameSync(true, manager,
				new RevisionHistory(64, Duration.ofMinutes(5), clock), clientUpdates, gson);
		Reverted together = restarted.revert(GAME, null, false, List.of(8L), snapshots, current);
		assertThat(field(together, "round")).isEqualTo(1);
		assertThat(field(together, "level")).isEqualTo(1);
	}

	@Test
	void aRevisionAfterTheCurrentOneIsUnknown() {
		JsonObject current = levelThenRound();
		assertThatThrownBy(() -> revert(false, current, 10L)).isInstanceOfSatisfying(RejectedException.class,
				e -> assertThat(reason(e)).isEqualTo(Reason.UNKNOWN_BASE));
	}

	@Test
	void permissionsAreCheckedOnTheChangeReverted() {
		JsonObject current = levelThenRound();
		Permissions permissions = new Permissions();
		permissions.setRound(true);
		assertThatThrownBy(() -> sync.revert(GAME, permissions, false, List.of(8L), Map.of(), current))
				.isInstanceOfSatisfying(RejectedException.class, e -> {
					assertThat(reason(e)).isEqualTo(Reason.PERMISSION);
					assertThat(e.getRejection().message()).isEqualTo("Permission(s) missing: level");
				});
		assertThat(stored).isEmpty();
	}

	@Test
	void aRevisionIsRevertedIfItsLastRevertIsntRevertedInTurn() {
		assertThat(GameSync.revertedBy(Map.of(), 8)).isNull();
		assertThat(GameSync.revertedBy(Map.of(8L, 10L), 8)).isEqualTo(10);
		// redone
		assertThat(GameSync.revertedBy(Map.of(8L, 10L, 10L, 11L), 8)).isNull();
		assertThat(GameSync.revertedBy(Map.of(8L, 10L, 10L, 11L), 10)).isEqualTo(11);
		// the redo undone
		assertThat(GameSync.revertedBy(Map.of(8L, 10L, 10L, 11L, 11L, 12L), 8)).isEqualTo(10);
	}

	@Test
	void anUndoBuiltOnARejectedUpdateIsRejected() throws Exception {
		clientUpdates.reject(GAME, "a", 2);
		assertThatThrownBy(() -> sync.checkBuiltOn(GAME, "a", new BuiltOn(BuiltOn.Kind.SEQ, 2)))
				.isInstanceOfSatisfying(RejectedException.class,
						e -> assertThat(reason(e)).isEqualTo(Reason.REJECTED_BASE));
		// its own base is the revision it reverts, nothing else is looked up
		sync.checkBuiltOn(GAME, "a", new BuiltOn(BuiltOn.Kind.SEQ, 1));
		sync.checkBuiltOn(GAME, "a", new BuiltOn(BuiltOn.Kind.REV, 99));
		sync.checkBuiltOn(GAME, "a", null);
	}

}
