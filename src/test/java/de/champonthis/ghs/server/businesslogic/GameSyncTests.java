package de.champonthis.ghs.server.businesslogic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import de.champonthis.ghs.server.businesslogic.GameSync.Base;
import de.champonthis.ghs.server.businesslogic.GameSync.Merged;
import de.champonthis.ghs.server.businesslogic.GameSync.Reason;
import de.champonthis.ghs.server.businesslogic.GameSync.RejectedException;
import de.champonthis.ghs.server.model.GameModel;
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
	}

}
