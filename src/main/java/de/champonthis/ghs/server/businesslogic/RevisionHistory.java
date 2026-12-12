package de.champonthis.ghs.server.businesslogic;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Each game's recent game states by revision, in memory only, for the merge to look up what an update was built
 * on. The history holds at most {@code ghs-server.historyRevisions} revisions per game and nothing older than
 * {@code ghs-server.historySeconds}, whether or not clients are connected, so an idle game's history empties on
 * its own.
 */
@Component
public class RevisionHistory {

	public static final int DEFAULT_MAX_REVISIONS = 64;
	public static final long DEFAULT_MAX_SECONDS = 5 * 60;

	private record Entry(long revision, Instant storedAt, String game) {
	}

	private final int maxRevisions;
	private final Duration maxAge;
	private final Clock clock;
	// oldest revision first
	private final ConcurrentHashMap<Long, Deque<Entry>> games = new ConcurrentHashMap<>();

	@Autowired
	public RevisionHistory(
			@Value("${ghs-server.historyRevisions:" + DEFAULT_MAX_REVISIONS + "}") int maxRevisions,
			@Value("${ghs-server.historySeconds:" + DEFAULT_MAX_SECONDS + "}") long maxSeconds) {
		this(maxRevisions, Duration.ofSeconds(maxSeconds), Clock.systemUTC());
	}

	public RevisionHistory(int maxRevisions, Duration maxAge, Clock clock) {
		this.maxRevisions = maxRevisions;
		this.maxAge = maxAge;
		this.clock = clock;
	}

	/**
	 * Stores the game, serialized, as the given revision of the game. Storing the newest revision again replaces
	 * its game and keeps its age, as a play time update does. Storing a lower revision, as loading an older game
	 * does, drops the revisions from there on.
	 */
	public void store(long gameId, long revision, String game) {
		Instant now = clock.instant();
		games.compute(gameId, (id, entries) -> {
			if (entries == null) {
				entries = new ArrayDeque<>();
			}
			Instant storedAt = now;
			while (!entries.isEmpty() && entries.peekLast().revision() >= revision) {
				Entry dropped = entries.pollLast();
				if (dropped.revision() == revision) {
					storedAt = dropped.storedAt();
				}
			}
			entries.addLast(new Entry(revision, storedAt, game));
			prune(entries, now);
			return entries.isEmpty() ? null : entries;
		});
	}

	/**
	 * The game at the given revision, a new tree on each call, or nothing if the history doesn't hold it (never
	 * stored or pruned).
	 */
	public Optional<JsonObject> gameAt(long gameId, long revision) {
		String game = read(gameId, entries -> entries.stream().filter(entry -> entry.revision() == revision)
				.map(Entry::game).findFirst().orElse(null), null);
		return Optional.ofNullable(game).map(json -> JsonParser.parseString(json).getAsJsonObject());
	}

	/**
	 * The revisions the history holds for the game, oldest first.
	 */
	public List<Long> revisions(long gameId) {
		return read(gameId, entries -> entries.stream().map(Entry::revision).toList(), List.of());
	}

	/**
	 * Prunes every game's history by age, idle games included.
	 */
	@Scheduled(fixedDelay = 60 * 1000)
	public void prune() {
		Instant now = clock.instant();
		for (Long gameId : games.keySet()) {
			games.computeIfPresent(gameId, (id, entries) -> {
				prune(entries, now);
				return entries.isEmpty() ? null : entries;
			});
		}
	}

	// reads the pruned history of a game atomically, a history pruned to nothing is removed
	private <T> T read(long gameId, Function<Deque<Entry>, T> reader, T none) {
		AtomicReference<T> result = new AtomicReference<>(none);
		games.computeIfPresent(gameId, (id, entries) -> {
			prune(entries, clock.instant());
			result.set(reader.apply(entries));
			return entries.isEmpty() ? null : entries;
		});
		return result.get();
	}

	// the oldest entries are first, by revision and by age
	private void prune(Deque<Entry> entries, Instant now) {
		while (entries.size() > maxRevisions) {
			entries.pollFirst();
		}
		Instant oldest = now.minus(maxAge);
		while (!entries.isEmpty() && entries.peekFirst().storedAt().isBefore(oldest)) {
			entries.pollFirst();
		}
	}

}
