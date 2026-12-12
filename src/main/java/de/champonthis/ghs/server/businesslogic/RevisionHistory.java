package de.champonthis.ghs.server.businesslogic;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Each game's recent game states by revision, in memory only, for the merge to look up what an update was built
 * on. The history holds at most {@code ghs-server.historyRevisions} revisions per game and nothing older than
 * {@code ghs-server.historySeconds}, whether or not clients are connected, so an idle game's history empties on
 * its own. It also records which revisions were reverted by an undo or redo by revision, and by which revision,
 * a few bytes each, kept for as long as {@link HandledSeqs} keeps a client's record and at most
 * {@link #MAX_REVERTS} per game, so that two players undoing the same revision revert it once.
 */
@Component
public class RevisionHistory {

	public static final int DEFAULT_MAX_REVISIONS = 64;
	public static final long DEFAULT_MAX_SECONDS = 5 * 60;
	// revert records kept per game, the oldest are dropped
	public static final int MAX_REVERTS = 1024;

	// label is the update's undoinfo, serialized, null if it had none
	private record Entry(long revision, Instant storedAt, String game, String label) {
	}

	// a revision reverted by the revision {@code by}
	private record Revert(long by, Instant storedAt) {
	}

	private final int maxRevisions;
	private final Duration maxAge;
	private final Clock clock;
	// oldest revision first
	private final ConcurrentHashMap<Long, Deque<Entry>> games = new ConcurrentHashMap<>();
	// by reverted revision, per game
	private final ConcurrentHashMap<Long, TreeMap<Long, Revert>> reverts = new ConcurrentHashMap<>();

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
	 * does, drops the revisions from there on, and the records of reverts stored after it.
	 */
	public void store(long gameId, long revision, String game) {
		store(gameId, revision, game, null);
	}

	/**
	 * Stores the game as {@link #store(long, long, String)} does, with the label ({@code undoinfo}) of the update
	 * that made it. Storing the newest revision again without a label keeps its label.
	 */
	public void store(long gameId, long revision, String game, JsonElement label) {
		String labelJson = label != null && !label.isJsonNull() ? label.toString() : null;
		Instant now = clock.instant();
		games.compute(gameId, (id, entries) -> {
			if (entries == null) {
				entries = new ArrayDeque<>();
			}
			Instant storedAt = now;
			String keptLabel = labelJson;
			while (!entries.isEmpty() && entries.peekLast().revision() >= revision) {
				Entry dropped = entries.pollLast();
				if (dropped.revision() == revision) {
					storedAt = dropped.storedAt();
					if (keptLabel == null) {
						keptLabel = dropped.label();
					}
				}
			}
			entries.addLast(new Entry(revision, storedAt, game, keptLabel));
			prune(entries, now);
			return entries.isEmpty() ? null : entries;
		});
		// reverts by revisions that are gone, or will be numbered anew
		reverts.computeIfPresent(gameId, (id, records) -> {
			records.values().removeIf(record -> record.by() > revision);
			return records.isEmpty() ? null : records;
		});
	}

	/**
	 * Records the revisions as reverted by the revision {@code by}, replacing earlier records of them: a revision
	 * reverted, redone and reverted again is reverted by the last.
	 */
	public void recordReverts(long gameId, Collection<Long> reverted, long by) {
		Instant now = clock.instant();
		reverts.compute(gameId, (id, records) -> {
			if (records == null) {
				records = new TreeMap<>();
			}
			for (long revision : reverted) {
				records.put(revision, new Revert(by, now));
			}
			pruneReverts(records, now);
			return records.isEmpty() ? null : records;
		});
	}

	/**
	 * The revert records of the game: each reverted revision, and the revision that last reverted it. Whether it
	 * is still reverted depends on whether that revert was reverted in turn (a redo).
	 */
	public Map<Long, Long> reverts(long gameId) {
		Map<Long, Long> result = new HashMap<>();
		reverts.computeIfPresent(gameId, (id, records) -> {
			pruneReverts(records, clock.instant());
			records.forEach((revision, record) -> result.put(revision, record.by()));
			return records.isEmpty() ? null : records;
		});
		return result;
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
	 * The labels ({@code undoinfo}) of the revisions after {@code after} up to {@code upTo} that the history holds
	 * and that have one, oldest first, each a new tree.
	 */
	public List<JsonElement> labels(long gameId, long after, long upTo) {
		return read(gameId, entries -> entries.stream()
				.filter(entry -> entry.revision() > after && entry.revision() <= upTo && entry.label() != null)
				.map(entry -> JsonParser.parseString(entry.label())).toList(), List.of());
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
		for (Long gameId : reverts.keySet()) {
			reverts.computeIfPresent(gameId, (id, records) -> {
				pruneReverts(records, now);
				return records.isEmpty() ? null : records;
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

	// revert records by count, the oldest reverted revisions first, and by the age of a client's record
	private static void pruneReverts(TreeMap<Long, Revert> records, Instant now) {
		while (records.size() > MAX_REVERTS) {
			records.pollFirstEntry();
		}
		Instant oldest = now.minus(HandledSeqs.MAX_AGE);
		records.values().removeIf(record -> record.storedAt().isBefore(oldest));
	}

}
