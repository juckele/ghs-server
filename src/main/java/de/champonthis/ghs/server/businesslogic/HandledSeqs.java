package de.champonthis.ghs.server.businesslogic;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The highest {@code seq} the server has handled from each client in each game, in memory only. A client
 * resends the updates the server hasn't acknowledged after a reconnect, the record keeps a resend from being
 * applied twice. A record is kept for a day after its last update.
 */
@Component
public class HandledSeqs {

	public static final Duration MAX_AGE = Duration.ofHours(24);

	private record Key(long gameId, String client) {
	}

	private record Handled(long seq, Instant at) {
	}

	private final ConcurrentHashMap<Key, Handled> handled = new ConcurrentHashMap<>();
	private final Clock clock;

	@Autowired
	public HandledSeqs() {
		this(Clock.systemUTC());
	}

	public HandledSeqs(Clock clock) {
		this.clock = clock;
	}

	/**
	 * The highest seq handled from the client in the game, 0 if none is known.
	 */
	public long lastHandled(long gameId, String client) {
		Handled last = current(new Key(gameId, client));
		return last != null ? last.seq() : 0;
	}

	public boolean isHandled(long gameId, String client, long seq) {
		return seq <= lastHandled(gameId, client);
	}

	/**
	 * Records the seq as handled, whether the update was applied or rejected.
	 */
	public void handled(long gameId, String client, long seq) {
		Instant now = clock.instant();
		handled.compute(new Key(gameId, client), (key, last) -> new Handled(
				last != null && !expired(last, now) ? Math.max(last.seq(), seq) : seq, now));
	}

	/**
	 * Drops the records of clients that sent nothing for a day.
	 */
	@Scheduled(fixedDelay = 60 * 60 * 1000)
	public void prune() {
		Instant now = clock.instant();
		handled.values().removeIf(last -> expired(last, now));
	}

	private Handled current(Key key) {
		Handled last = handled.get(key);
		return last != null && !expired(last, clock.instant()) ? last : null;
	}

	private static boolean expired(Handled handled, Instant now) {
		return handled.at().isBefore(now.minus(MAX_AGE));
	}

}
