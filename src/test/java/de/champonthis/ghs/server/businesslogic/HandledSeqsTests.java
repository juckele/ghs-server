package de.champonthis.ghs.server.businesslogic;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class HandledSeqsTests {

	private final MutableClock clock = new MutableClock();
	private final HandledSeqs handledSeqs = new HandledSeqs(clock);

	@Test
	void unknownClientHasHandledNothing() {
		assertThat(handledSeqs.lastHandled(1, "a")).isZero();
		assertThat(handledSeqs.isHandled(1, "a", 1)).isFalse();
	}

	@Test
	void seqsUpToTheLastHandledAreHandled() {
		handledSeqs.handled(1, "a", 1);
		handledSeqs.handled(1, "a", 2);
		assertThat(handledSeqs.lastHandled(1, "a")).isEqualTo(2);
		assertThat(handledSeqs.isHandled(1, "a", 1)).isTrue();
		assertThat(handledSeqs.isHandled(1, "a", 2)).isTrue();
		assertThat(handledSeqs.isHandled(1, "a", 3)).isFalse();
	}

	@Test
	void lastHandledNeverGoesBack() {
		handledSeqs.handled(1, "a", 5);
		handledSeqs.handled(1, "a", 3);
		assertThat(handledSeqs.lastHandled(1, "a")).isEqualTo(5);
	}

	@Test
	void seqsArePerClientAndGame() {
		handledSeqs.handled(1, "a", 4);
		assertThat(handledSeqs.lastHandled(1, "b")).isZero();
		assertThat(handledSeqs.lastHandled(2, "a")).isZero();
	}

	@Test
	void recordIsKeptForADayAfterTheLastUpdate() {
		handledSeqs.handled(1, "a", 4);
		clock.advance(Duration.ofHours(23));
		handledSeqs.handled(1, "a", 5);
		clock.advance(Duration.ofHours(23));
		assertThat(handledSeqs.lastHandled(1, "a")).isEqualTo(5);

		clock.advance(Duration.ofHours(1).plusSeconds(1));
		assertThat(handledSeqs.lastHandled(1, "a")).isZero();
		// an expired record doesn't count when the client comes back
		handledSeqs.handled(1, "a", 2);
		assertThat(handledSeqs.lastHandled(1, "a")).isEqualTo(2);
	}

	@Test
	void pruneDropsExpiredRecords() {
		handledSeqs.handled(1, "a", 4);
		clock.advance(Duration.ofHours(12));
		handledSeqs.handled(1, "b", 7);
		clock.advance(Duration.ofHours(12).plusSeconds(1));
		handledSeqs.prune();
		assertThat(handledSeqs.lastHandled(1, "a")).isZero();
		assertThat(handledSeqs.lastHandled(1, "b")).isEqualTo(7);
	}

}
