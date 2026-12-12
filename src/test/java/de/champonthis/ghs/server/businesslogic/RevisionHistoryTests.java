package de.champonthis.ghs.server.businesslogic;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

class RevisionHistoryTests {

	private final MutableClock clock = new MutableClock();
	private final RevisionHistory history = new RevisionHistory(RevisionHistory.DEFAULT_MAX_REVISIONS,
			Duration.ofSeconds(RevisionHistory.DEFAULT_MAX_SECONDS), clock);

	private static String game(long revision, int round) {
		return "{\"revision\":" + revision + ",\"round\":" + round + "}";
	}

	private int roundAt(long gameId, long revision) {
		return history.gameAt(gameId, revision).orElseThrow().get("round").getAsInt();
	}

	@Test
	void limitsAre64RevisionsAnd5Minutes() {
		assertThat(RevisionHistory.DEFAULT_MAX_REVISIONS).isEqualTo(64);
		assertThat(RevisionHistory.DEFAULT_MAX_SECONDS).isEqualTo(5 * 60);
	}

	@Test
	void storedRevisionsCanBeLookedUp() {
		history.store(1, 7, game(7, 1));
		history.store(1, 8, game(8, 2));
		assertThat(roundAt(1, 7)).isEqualTo(1);
		assertThat(roundAt(1, 8)).isEqualTo(2);
		assertThat(history.gameAt(1, 9)).isEmpty();
		assertThat(history.gameAt(2, 7)).isEmpty();
		assertThat(history.revisions(1)).containsExactly(7L, 8L);
	}

	@Test
	void eachLookupIsANewTree() {
		history.store(1, 7, game(7, 1));
		JsonObject game = history.gameAt(1, 7).orElseThrow();
		game.addProperty("round", 5);
		assertThat(roundAt(1, 7)).isEqualTo(1);
	}

	@Test
	void historyIsPrunedByCount() {
		LongStream.rangeClosed(1, 70).forEach(revision -> history.store(1, revision, game(revision, 0)));
		assertThat(history.revisions(1)).hasSize(64).startsWith(7L).endsWith(70L);
		assertThat(history.gameAt(1, 6)).isEmpty();
		assertThat(history.gameAt(1, 7)).isPresent();
	}

	@Test
	void historyIsPrunedByAge() {
		history.store(1, 1, game(1, 1));
		clock.advance(Duration.ofMinutes(3));
		history.store(1, 2, game(2, 2));
		clock.advance(Duration.ofMinutes(2));
		// exactly 5 minutes old is not older than 5 minutes
		assertThat(history.revisions(1)).containsExactly(1L, 2L);

		clock.advance(Duration.ofSeconds(1));
		assertThat(history.gameAt(1, 1)).isEmpty();
		assertThat(roundAt(1, 2)).isEqualTo(2);

		clock.advance(Duration.ofMinutes(3));
		assertThat(history.gameAt(1, 2)).isEmpty();
		assertThat(history.revisions(1)).isEmpty();
	}

	@Test
	void storingPrunesByAgeToo() {
		history.store(1, 1, game(1, 1));
		clock.advance(Duration.ofMinutes(6));
		history.store(1, 2, game(2, 2));
		assertThat(history.revisions(1)).containsExactly(2L);
	}

	@Test
	void anIdleGamesHistoryEmptiesOnItsOwn() {
		history.store(1, 1, game(1, 1));
		history.store(2, 1, game(1, 1));
		clock.advance(Duration.ofMinutes(4));
		history.store(2, 2, game(2, 2));
		clock.advance(Duration.ofMinutes(2));
		history.prune();
		assertThat(history.revisions(1)).isEmpty();
		assertThat(history.revisions(2)).containsExactly(2L);
	}

	@Test
	void historyIsPerGame() {
		history.store(1, 5, game(5, 1));
		history.store(2, 5, game(5, 2));
		assertThat(roundAt(1, 5)).isEqualTo(1);
		assertThat(roundAt(2, 5)).isEqualTo(2);

		// one busy game doesn't push out another's revisions
		LongStream.rangeClosed(6, 100).forEach(revision -> history.store(1, revision, game(revision, 0)));
		assertThat(history.gameAt(1, 5)).isEmpty();
		assertThat(roundAt(2, 5)).isEqualTo(2);
		assertThat(history.revisions(2)).containsExactly(5L);
	}

	@Test
	void storingTheNewestRevisionAgainReplacesItAndKeepsItsAge() {
		history.store(1, 1, game(1, 1));
		history.store(1, 2, game(2, 2));
		clock.advance(Duration.ofMinutes(4));
		// a play time update stores the same revision
		history.store(1, 2, game(2, 3));
		assertThat(history.revisions(1)).containsExactly(1L, 2L);
		assertThat(roundAt(1, 2)).isEqualTo(3);

		clock.advance(Duration.ofMinutes(1).plusSeconds(1));
		assertThat(history.revisions(1)).isEmpty();
	}

	@Test
	void storingALowerRevisionDropsTheRevisionsFromThereOn() {
		LongStream.rangeClosed(1, 5).forEach(revision -> history.store(1, revision, game(revision, 0)));
		history.store(1, 3, game(3, 9));
		assertThat(history.revisions(1)).containsExactly(1L, 2L, 3L);
		assertThat(roundAt(1, 3)).isEqualTo(9);
		history.store(1, 4, game(4, 9));
		assertThat(history.revisions(1)).isEqualTo(List.of(1L, 2L, 3L, 4L));
	}

	@Test
	void smallerLimitsAreKept() {
		RevisionHistory small = new RevisionHistory(2, Duration.ofSeconds(10), clock);
		LongStream.rangeClosed(1, 3).forEach(revision -> small.store(1, revision, game(revision, 0)));
		assertThat(small.revisions(1)).containsExactly(2L, 3L);
		clock.advance(Duration.ofSeconds(11));
		assertThat(small.revisions(1)).isEmpty();
	}


	@Test
	void labelsAreKeptWithTheirRevisions() {
		JsonArray label = new JsonArray();
		label.add("nextRound");
		history.store(1, 7, game(7, 1));
		history.store(1, 8, game(8, 2), label);
		history.store(1, 9, game(9, 2));
		assertThat(history.labels(1, 7, 9)).containsExactly(label);
		assertThat(history.labels(1, 8, 9)).isEmpty();
		// storing the newest revision again without a label, as a play time update does, keeps it
		history.store(1, 9, game(9, 3), label);
		history.store(1, 9, game(9, 3));
		assertThat(history.labels(1, 8, 9)).containsExactly(label);
	}

	@Test
	void revertsAreRecordedAndALaterRevertReplacesAnEarlierOne() {
		history.recordReverts(1, List.of(8L, 7L), 9);
		assertThat(history.reverts(1)).isEqualTo(Map.of(8L, 9L, 7L, 9L));
		assertThat(history.reverts(2)).isEmpty();
		// 9 redone by 10, then 8 reverted again by 11
		history.recordReverts(1, List.of(9L), 10);
		history.recordReverts(1, List.of(8L), 11);
		assertThat(history.reverts(1)).isEqualTo(Map.of(7L, 9L, 8L, 11L, 9L, 10L));
	}

	@Test
	void revertRecordsOutliveTheRevisionsForADay() {
		history.store(1, 8, game(8, 0));
		history.recordReverts(1, List.of(7L), 8);
		clock.advance(Duration.ofHours(1));
		assertThat(history.revisions(1)).isEmpty();
		assertThat(history.reverts(1)).containsEntry(7L, 8L);
		clock.advance(HandledSeqs.MAX_AGE);
		history.prune();
		assertThat(history.reverts(1)).isEmpty();
	}

	@Test
	void revertRecordsArePrunedByCountOldestRevisionFirst() {
		LongStream.rangeClosed(1, RevisionHistory.MAX_REVERTS + 2)
				.forEach(revision -> history.recordReverts(1, List.of(revision), 5000 + revision));
		Map<Long, Long> reverts = history.reverts(1);
		assertThat(reverts).hasSize(RevisionHistory.MAX_REVERTS).doesNotContainKeys(1L, 2L).containsKey(3L);
	}

	@Test
	void storingALowerRevisionDropsTheRevertsMadeAfterIt() {
		history.recordReverts(1, List.of(4L), 5);
		history.recordReverts(1, List.of(6L), 7);
		// the newest revision stored again, as a play time update does, keeps them
		history.store(1, 7, game(7, 0));
		assertThat(history.reverts(1)).containsOnlyKeys(4L, 6L);
		// an older game loaded
		history.store(1, 5, game(5, 0));
		assertThat(history.reverts(1)).isEqualTo(Map.of(4L, 5L));
	}
}
