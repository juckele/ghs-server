package de.champonthis.ghs.server.businesslogic;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Each client's recent updates by {@code seq}, in memory only, for the merge to look up an update built on the
 * client's own earlier update ({@code builtOn: "seq N"}). An accepted update is kept with its game state, pruned
 * like the {@link RevisionHistory}: at most {@code ghs-server.historyRevisions} updates per client and nothing
 * older than {@code ghs-server.historySeconds}. A rejected update is kept without its game state, for as long as
 * {@link HandledSeqs} keeps the client's record, so that a rejection carries forward to every later update built
 * on it.
 */
@Component
public class ClientUpdates {

	// rejections kept per client beyond the age limit's reach, the oldest are dropped
	public static final int MAX_REJECTED = 1024;

	/**
	 * What the server knows of a client's update.
	 */
	public sealed interface Lookup permits Accepted, Rejected, Unknown {
	}

	/**
	 * The update was merged.
	 *
	 * @param game     the update's game state as the client sent it, a new tree on each lookup
	 * @param revision the server revision it was stored as
	 */
	public record Accepted(JsonObject game, long revision) implements Lookup {
	}

	/** The update was rejected, or failed, so everything built on it is rejected too. */
	public record Rejected() implements Lookup {
	}

	/** Never seen, or pruned. */
	public record Unknown() implements Lookup {
	}

	private record Key(long gameId, String client) {
	}

	// game is null for a rejected update
	private record Update(String game, long revision, Instant storedAt) {
	}

	private final int maxUpdates;
	private final Duration maxAge;
	private final Clock clock;
	// by seq, per client
	private final ConcurrentHashMap<Key, TreeMap<Long, Update>> clients = new ConcurrentHashMap<>();

	@Autowired
	public ClientUpdates(
			@Value("${ghs-server.historyRevisions:" + RevisionHistory.DEFAULT_MAX_REVISIONS + "}") int maxUpdates,
			@Value("${ghs-server.historySeconds:" + RevisionHistory.DEFAULT_MAX_SECONDS + "}") long maxSeconds) {
		this(maxUpdates, Duration.ofSeconds(maxSeconds), Clock.systemUTC());
	}

	public ClientUpdates(int maxUpdates, Duration maxAge, Clock clock) {
		this.maxUpdates = maxUpdates;
		this.maxAge = maxAge;
		this.clock = clock;
	}

	/**
	 * Records the update as merged, stored as the given server revision.
	 */
	public void accept(long gameId, String client, long seq, JsonObject game, long revision) {
		put(gameId, client, seq, new Update(game.toString(), revision, clock.instant()));
	}

	/**
	 * Records the update as rejected, or as failed before it could be merged.
	 */
	public void reject(long gameId, String client, long seq) {
		put(gameId, client, seq, new Update(null, 0, clock.instant()));
	}

	public Lookup lookup(long gameId, String client, long seq) {
		AtomicReference<Lookup> result = new AtomicReference<>(new Unknown());
		clients.computeIfPresent(new Key(gameId, client), (key, updates) -> {
			prune(updates, clock.instant());
			Update update = updates.get(seq);
			if (update != null) {
				result.set(update.game() == null ? new Rejected()
						: new Accepted(JsonParser.parseString(update.game()).getAsJsonObject(), update.revision()));
			}
			return updates.isEmpty() ? null : updates;
		});
		return result.get();
	}

	/**
	 * Prunes every client's updates by age, idle clients included.
	 */
	@Scheduled(fixedDelay = 60 * 1000)
	public void prune() {
		Instant now = clock.instant();
		for (Key key : clients.keySet()) {
			clients.computeIfPresent(key, (id, updates) -> {
				prune(updates, now);
				return updates.isEmpty() ? null : updates;
			});
		}
	}

	private void put(long gameId, String client, long seq, Update update) {
		clients.compute(new Key(gameId, client), (key, updates) -> {
			if (updates == null) {
				updates = new TreeMap<>();
			}
			updates.put(seq, update);
			prune(updates, update.storedAt());
			return updates.isEmpty() ? null : updates;
		});
	}

	// accepted updates by count and age, the oldest first; rejections by their own count and the record's age
	private void prune(TreeMap<Long, Update> updates, Instant now) {
		Instant oldestAccepted = now.minus(maxAge);
		Instant oldestRejected = now.minus(HandledSeqs.MAX_AGE);
		int accepted = 0;
		int rejected = 0;
		var entries = updates.descendingMap().entrySet().iterator();
		while (entries.hasNext()) {
			Map.Entry<Long, Update> entry = entries.next();
			Update update = entry.getValue();
			boolean keep;
			if (update.game() != null) {
				keep = ++accepted <= maxUpdates && !update.storedAt().isBefore(oldestAccepted);
			} else {
				keep = ++rejected <= MAX_REJECTED && !update.storedAt().isBefore(oldestRejected);
			}
			if (!keep) {
				entries.remove();
			}
		}
	}

}
