package de.champonthis.ghs.server.businesslogic;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import de.champonthis.ghs.server.businesslogic.ClientUpdates.Accepted;
import de.champonthis.ghs.server.businesslogic.ClientUpdates.Rejected;
import de.champonthis.ghs.server.businesslogic.ClientUpdates.Unknown;

class ClientUpdatesTests {

	private final MutableClock clock = new MutableClock();
	private final ClientUpdates updates = new ClientUpdates(RevisionHistory.DEFAULT_MAX_REVISIONS,
			Duration.ofSeconds(RevisionHistory.DEFAULT_MAX_SECONDS), clock);

	private static JsonObject game(int round) {
		JsonObject game = new JsonObject();
		game.addProperty("round", round);
		return game;
	}

	@Test
	void acceptedUpdatesCanBeLookedUpBySeq() {
		updates.accept(1, "a", 1, game(1), 7);
		updates.accept(1, "a", 2, game(2), 9);
		Accepted second = (Accepted) updates.lookup(1, "a", 2);
		assertThat(second.game().get("round").getAsInt()).isEqualTo(2);
		assertThat(second.revision()).isEqualTo(9);
		assertThat(updates.lookup(1, "a", 3)).isInstanceOf(Unknown.class);
		assertThat(updates.lookup(1, "b", 1)).isInstanceOf(Unknown.class);
		assertThat(updates.lookup(2, "a", 1)).isInstanceOf(Unknown.class);
	}

	@Test
	void eachLookupIsANewTree() {
		JsonObject game = game(1);
		updates.accept(1, "a", 1, game, 7);
		game.addProperty("round", 3);
		((Accepted) updates.lookup(1, "a", 1)).game().addProperty("round", 5);
		assertThat(((Accepted) updates.lookup(1, "a", 1)).game().get("round").getAsInt()).isEqualTo(1);
	}

	@Test
	void aRejectionReplacesThePlaceholderAndAnAcceptanceTheRejection() {
		updates.reject(1, "a", 1);
		assertThat(updates.lookup(1, "a", 1)).isInstanceOf(Rejected.class);
		updates.accept(1, "a", 1, game(1), 7);
		assertThat(updates.lookup(1, "a", 1)).isInstanceOf(Accepted.class);
	}

	@Test
	void acceptedUpdatesArePrunedByCount() {
		LongStream.rangeClosed(1, 70).forEach(seq -> updates.accept(1, "a", seq, game((int) seq), seq));
		assertThat(updates.lookup(1, "a", 6)).isInstanceOf(Unknown.class);
		assertThat(updates.lookup(1, "a", 7)).isInstanceOf(Accepted.class);
		assertThat(updates.lookup(1, "a", 70)).isInstanceOf(Accepted.class);
	}

	@Test
	void acceptedUpdatesArePrunedByAgeEvenWhenIdle() {
		updates.accept(1, "a", 1, game(1), 7);
		clock.advance(Duration.ofMinutes(4));
		updates.accept(1, "a", 2, game(2), 8);
		clock.advance(Duration.ofMinutes(2));
		updates.prune();
		assertThat(updates.lookup(1, "a", 1)).isInstanceOf(Unknown.class);
		assertThat(updates.lookup(1, "a", 2)).isInstanceOf(Accepted.class);
		clock.advance(Duration.ofMinutes(4));
		assertThat(updates.lookup(1, "a", 2)).isInstanceOf(Unknown.class);
	}

	@Test
	void rejectionsOutliveTheHistorySoTheyCarryForward() {
		updates.reject(1, "a", 1);
		LongStream.rangeClosed(2, 100).forEach(seq -> updates.accept(1, "a", seq, game(0), seq));
		clock.advance(Duration.ofHours(1));
		updates.prune();
		assertThat(updates.lookup(1, "a", 1)).isInstanceOf(Rejected.class);
		assertThat(updates.lookup(1, "a", 100)).isInstanceOf(Unknown.class);
		clock.advance(HandledSeqs.MAX_AGE);
		assertThat(updates.lookup(1, "a", 1)).isInstanceOf(Unknown.class);
	}

	@Test
	void rejectionsAreLimitedPerClient() {
		LongStream.rangeClosed(1, ClientUpdates.MAX_REJECTED + 1).forEach(seq -> updates.reject(1, "a", seq));
		assertThat(updates.lookup(1, "a", 1)).isInstanceOf(Unknown.class);
		assertThat(updates.lookup(1, "a", 2)).isInstanceOf(Rejected.class);
	}

}
