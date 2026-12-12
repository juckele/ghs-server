package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import de.champonthis.ghs.server.TestUtils.TestHandler;

/**
 * Undo and redo by revision, with the merge switch on: a {@code game-undo} or {@code game-redo} names the
 * revisions it reverts in {@code revert}. The history keeps 4 revisions here, so that a test can revert one the
 * server pruned.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = { "ghs-server.merge=true",
		"ghs-server.historyRevisions=4" })
@ActiveProfiles("test")
class UndoByRevisionServerTests {

	@LocalServerPort
	private int port;

	private RestClient restClient;
	private StandardWebSocketClient wsClient;
	private String wsUrl;
	private String code;
	private final List<TestHandler> handlers = new ArrayList<>();

	private final int timeout = 5;
	private final int shortTimeout = 1;

	@BeforeEach
	void setUp() {
		wsUrl = "ws://localhost:" + port + "/";
		wsClient = new StandardWebSocketClient();
		code = "undo-" + UUID.randomUUID();
		restClient = RestClient.builder()
				.baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				})
				.build();
	}

	@AfterEach
	void tearDown() throws IOException {
		for (TestHandler handler : handlers) {
			handler.session.close();
		}
	}

	/** Connects and sends request-game, naming the client unless it is null. */
	private TestHandler connect(String client) throws Exception {
		TestHandler handler;
		if (client == null) {
			handler = connectAndRequestGame(code, wsClient, wsUrl);
		} else {
			handler = new TestHandler();
			handler.session = wsClient.execute(handler, wsUrl).get(timeout, TimeUnit.SECONDS);
			JsonObject request = new JsonObject();
			request.addProperty("type", "request-game");
			request.addProperty("code", code);
			request.addProperty("client", client);
			send(handler, request);
		}
		handlers.add(handler);
		return handler;
	}

	private static void send(TestHandler handler, JsonObject message) throws IOException {
		handler.session.sendMessage(new TextMessage(message.toString()));
	}

	private JsonObject storedGame() {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		return JsonParser.parseString(restGet(restClient, "/game", headers).getBody()).getAsJsonObject();
	}

	private JsonObject update(String type, JsonObject payload, String client, Long seq, String builtOn) {
		JsonObject message = new JsonObject();
		message.addProperty("type", type);
		message.addProperty("code", code);
		message.add("payload", payload);
		if (client != null) {
			message.addProperty("client", client);
		}
		if (seq != null) {
			message.addProperty("seq", seq);
		}
		if (builtOn != null) {
			message.addProperty("builtOn", builtOn);
		}
		return message;
	}

	/**
	 * An undo or redo by revision: {@code payload} is the client's own game state after it, {@code revert} the
	 * revisions it reverts.
	 */
	private JsonObject revert(String type, JsonObject payload, String client, long seq, String builtOn,
			long... revisions) {
		JsonObject message = update(type, payload, client, seq, builtOn);
		JsonArray revert = new JsonArray();
		for (long revision : revisions) {
			revert.add(revision);
		}
		message.add("revert", revert);
		return message;
	}

	private static JsonArray label(String... info) {
		JsonArray label = new JsonArray();
		for (String value : info) {
			label.add(value);
		}
		return label;
	}

	private static JsonObject reverted(long... revisionAndBy) {
		JsonObject reverted = new JsonObject();
		for (int i = 0; i < revisionAndBy.length; i += 2) {
			reverted.addProperty(String.valueOf(revisionAndBy[i]), revisionAndBy[i + 1]);
		}
		return reverted;
	}

	// the game with a revision and the given top-level fields set
	private static JsonObject with(JsonObject base, long revision, Object... fields) {
		JsonObject game = base.deepCopy();
		game.addProperty("revision", revision);
		for (int i = 0; i < fields.length; i += 2) {
			game.addProperty((String) fields[i], (Number) fields[i + 1]);
		}
		return game;
	}

	private static long revision(JsonObject message) {
		return message.getAsJsonObject("payload").get("revision").getAsLong();
	}

	private static int field(JsonObject message, String field) {
		return message.getAsJsonObject("payload").get(field).getAsInt();
	}

	/**
	 * A sends a change, which every client receives; returns the revision it was stored as.
	 */
	private long change(TestHandler sender, String client, long seq, JsonObject payload, String builtOn,
			TestHandler... others) throws Exception {
		JsonObject message = update("game", payload, client, seq, builtOn);
		send(sender, message);
		JsonObject own = sender.waitForType("game", timeout);
		for (TestHandler other : others) {
			other.waitForType("game", timeout);
		}
		return revision(own);
	}

	/**
	 * Undo #N: the reverse of N's change merges into the current game as the next revision, so another player's
	 * later change stays. Every other client gets it as a plain game, with the label naming what it reverted and
	 * {@code reverted} mapping N to the new revision; the sender gets the same with its ack.
	 */
	@Test
	void anUndoRevertsTheRevisionAndEveryoneGetsAPlainGame() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		TestHandler today = connect(null);
		today.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject levelChange = update("game", with(base, revision + 1, "level", 4), "a", 1L, "rev " + revision);
		levelChange.add("undoinfo", label("setLevel", "4"));
		send(a, levelChange);
		a.waitForType("game", timeout);
		b.waitForType("game", timeout);
		today.waitForType("game", timeout);
		JsonObject afterLevel = storedGame();
		long round = change(b, "b", 1L, with(afterLevel, revision + 2, "round", 2), "rev " + (revision + 1), a,
				today);
		assertThat(round).isEqualTo(revision + 2);

		JsonObject undo = revert("game-undo", with(afterLevel, revision + 2, "level", base.get("level").getAsInt()),
				"a", 2L, "rev " + (revision + 2), revision + 1);
		undo.add("undoinfo", label("setLevel", "4"));
		send(a, undo);

		JsonObject own = a.waitForType("game", timeout);
		assertThat(own.get("ack").getAsLong()).isEqualTo(2);
		assertThat(revision(own)).isEqualTo(revision + 3);
		assertThat(field(own, "level")).isEqualTo(base.get("level").getAsInt());
		assertThat(field(own, "round")).as("B's later change stays").isEqualTo(2);
		assertThat(own.get("undoinfo")).isEqualTo(label("undo", String.valueOf(revision + 1)));
		assertThat(own.get("reverted")).isEqualTo(reverted(revision + 1, revision + 3));

		JsonObject toB = b.waitForType("game", timeout);
		assertThat(toB).as("a plain game, not game-undo").isNotNull();
		assertThat(revision(toB)).isEqualTo(revision + 3);
		assertThat(toB.get("ack").getAsLong()).isEqualTo(1);
		assertThat(toB.get("undoinfo")).isEqualTo(label("undo", String.valueOf(revision + 1)));
		assertThat(toB.get("reverted")).isEqualTo(reverted(revision + 1, revision + 3));
		JsonObject toToday = today.waitForType("game", timeout);
		assertThat(revision(toToday)).isEqualTo(revision + 3);
		assertThat(toToday.get("undoinfo")).isEqualTo(label("undo", String.valueOf(revision + 1)));
		assertThat(toToday.has("ack")).isFalse();
		assertThat(b.waitForType("game-undo", shortTimeout)).isNull();

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 3);
		assertThat(stored.get("level").getAsInt()).isEqualTo(base.get("level").getAsInt());
		assertThat(stored.get("round").getAsInt()).isEqualTo(2);
	}

	/**
	 * The design's two players undoing the same revision: the first reverts it, the second changes nothing and
	 * isn't rejected. It gets the current game with its ack, and {@code reverted} naming the revert that did it.
	 */
	@Test
	void twoPlayersUndoingTheSameRevisionRevertItOnce() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();
		long changed = change(a, "a", 1L, with(base, revision + 1, "level", 4), "rev " + revision, b);

		// both built on the changed revision, before either undo landed
		send(a, revert("game-undo", with(base, revision + 1), "a", 2L, "rev " + changed, changed));
		JsonObject ownToA = a.waitForType("game", timeout);
		send(b, revert("game-undo", with(base, revision + 1), "b", 1L, "rev " + changed, changed));

		assertThat(revision(ownToA)).isEqualTo(revision + 2);
		assertThat(ownToA.get("reverted")).isEqualTo(reverted(changed, revision + 2));
		JsonObject aToB = b.waitForType("game", timeout);
		assertThat(aToB.get("ack").getAsLong()).as("B's undo not handled yet").isZero();
		JsonObject ownToB = b.waitForType("game", timeout);
		assertThat(ownToB.get("ack").getAsLong()).isEqualTo(1);
		assertThat(revision(ownToB)).isEqualTo(revision + 2);
		assertThat(ownToB.get("reverted")).isEqualTo(reverted(changed, revision + 2));
		assertThat(ownToB.has("undoinfo")).as("nothing new to log").isFalse();
		assertThat(b.waitForType("rejected", shortTimeout)).isNull();
		assertThat(a.waitForType("game", shortTimeout)).as("nothing to broadcast").isNull();

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 2);
		assertThat(stored.get("level").getAsInt()).isEqualTo(base.get("level").getAsInt());
	}

	/**
	 * Redo #R names the revert R and re-applies what it reverted, merged the same way. Two redos of the same revert
	 * redo once, and the revision redone can be undone again.
	 */
	@Test
	void aRedoReappliesWhatTheRevertReverted() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();
		long changed = change(a, "a", 1L, with(base, revision + 1, "level", 4), "rev " + revision, b);
		send(a, revert("game-undo", with(base, revision + 1), "a", 2L, "rev " + changed, changed));
		long undone = revision(a.waitForType("game", timeout));
		b.waitForType("game", timeout);

		send(a, revert("game-redo", with(base, revision + 1, "level", 4), "a", 3L, "rev " + undone, undone));
		JsonObject own = a.waitForType("game", timeout);
		assertThat(own.get("ack").getAsLong()).isEqualTo(3);
		assertThat(revision(own)).isEqualTo(revision + 3);
		assertThat(field(own, "level")).isEqualTo(4);
		assertThat(own.get("undoinfo")).isEqualTo(label("redo", String.valueOf(undone)));
		assertThat(own.get("reverted")).isEqualTo(reverted(undone, revision + 3));
		JsonObject toB = b.waitForType("game", timeout);
		assertThat(toB.get("undoinfo")).isEqualTo(label("redo", String.valueOf(undone)));
		assertThat(b.waitForType("game-redo", shortTimeout)).isNull();

		send(b, revert("game-redo", with(base, revision + 1, "level", 4), "b", 1L, "rev " + undone, undone));
		JsonObject sameRedo = b.waitForType("game", timeout);
		assertThat(sameRedo.get("ack").getAsLong()).isEqualTo(1);
		assertThat(revision(sameRedo)).as("redone once").isEqualTo(revision + 3);

		send(a, revert("game-undo", with(base, revision + 1), "a", 4L, "rev " + (revision + 3), changed));
		JsonObject again = a.waitForType("game", timeout);
		assertThat(revision(again)).isEqualTo(revision + 4);
		assertThat(field(again, "level")).isEqualTo(base.get("level").getAsInt());
		assertThat(again.get("reverted")).isEqualTo(reverted(changed, revision + 4));

		// a redo of a change that is no revert
		b.waitForType("game", timeout);
		long round = change(a, "a", 5L, with(again.getAsJsonObject("payload"), revision + 5, "round", 2),
				"rev " + (revision + 4), b);
		send(a, revert("game-redo", with(base, revision + 5), "a", 6L, "rev " + round, round));
		JsonObject rejected = a.waitForType("rejected", timeout);
		assertThat(rejected.get("seq").getAsLong()).isEqualTo(6);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("not-a-revert");
	}

	/**
	 * Undoing back to a row reverts each later revision, newest first, as one revision. If one of them collides,
	 * none lands.
	 */
	@Test
	void severalStepsRevertAsOneRevisionAllOrNone() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();
		JsonObject first = with(base, revision + 1, "level", 4);
		long one = change(a, "a", 1L, first, "rev " + revision, b);
		JsonObject second = with(first, revision + 2, "round", 2);
		long two = change(a, "a", 2L, second, "seq 1", b);

		send(a, revert("game-undo", with(base, revision + 2), "a", 3L, "seq 2", one, two));
		JsonObject own = a.waitForType("game", timeout);
		assertThat(revision(own)).isEqualTo(revision + 3);
		assertThat(field(own, "level")).isEqualTo(base.get("level").getAsInt());
		assertThat(field(own, "round")).isEqualTo(base.get("round").getAsInt());
		assertThat(own.get("undoinfo")).isEqualTo(label("undo", String.valueOf(two), String.valueOf(one)));
		assertThat(own.get("reverted")).isEqualTo(reverted(two, revision + 3, one, revision + 3));
		JsonObject toB = b.waitForType("game", timeout);
		assertThat(revision(toB)).isEqualTo(revision + 3);
		assertThat(b.waitForType("game", shortTimeout)).as("one revision").isNull();

		// two more changes of A's, then B changes the level: undoing both of A's collides on the first
		JsonObject reverted = own.getAsJsonObject("payload");
		JsonObject third = with(reverted, revision + 4, "level", 4);
		long three = change(a, "a", 4L, third, "rev " + (revision + 3), b);
		long four = change(a, "a", 5L, with(third, revision + 5, "round", 2), "seq 4", b);
		change(b, "b", 1L, with(storedGame(), revision + 6, "level", 6), "rev " + four, a);
		send(a, revert("game-undo", with(reverted, revision + 6), "a", 6L, "rev " + (revision + 6), three, four));
		JsonObject rejected = a.waitForType("rejected", timeout);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("collision");
		assertThat(rejected.getAsJsonArray("groups")).containsExactly(new JsonPrimitive("value:party/level"));
		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 6);
		assertThat(stored.get("round").getAsInt()).as("the round's revert didn't land either").isEqualTo(2);
		assertThat(b.waitForType("game", shortTimeout)).isNull();
	}

	/**
	 * A revert collides with a later change to the same collision group: the sender gets a rejection and the
	 * current game, the others get nothing.
	 */
	@Test
	void anUndoCollidingWithALaterChangeIsRejected() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();
		long changed = change(a, "a", 1L, with(base, revision + 1, "level", 4), "rev " + revision, b);
		change(b, "b", 1L, with(base, revision + 2, "level", 5), "rev " + changed, a);

		send(a, revert("game-undo", with(base, revision + 2), "a", 2L, "rev " + (revision + 2), changed));
		JsonObject rejected = a.waitForType("rejected", timeout);
		assertThat(rejected.get("seq").getAsLong()).isEqualTo(2);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("collision");
		assertThat(rejected.getAsJsonArray("groups")).containsExactly(new JsonPrimitive("value:party/level"));
		JsonObject current = a.waitForType("game", timeout);
		assertThat(current.get("ack").getAsLong()).isEqualTo(2);
		assertThat(field(current, "level")).isEqualTo(5);
		assertThat(b.waitForType("game", shortTimeout)).isNull();
		assertThat(storedGame().get("revision").getAsLong()).isEqualTo(revision + 2);
	}

	/**
	 * The server keeps 4 revisions here. A revision it pruned is rejected as an unknown base unless the client
	 * sends its snapshots from before and after it, which the server then reverts.
	 */
	@Test
	void aPrunedRevisionIsRevertedWithTheClientsSnapshots() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();
		JsonObject before = with(base, revision);
		JsonObject after = with(base, revision + 1, "level", 4);
		long changed = change(a, "a", 1L, after, "rev " + revision, b);
		JsonObject game = after;
		for (long seq = 1; seq <= 4; seq++) {
			game = with(game, revision + 1 + seq, "playerCount", (int) seq + 1);
			change(b, "b", seq, game, "rev " + (revision + seq), a);
		}

		send(a, revert("game-undo", with(game, revision + 5), "a", 2L, "rev " + (revision + 5), changed));
		assertThat(a.waitForType("rejected", timeout).get("reason").getAsString()).isEqualTo("unknown-base");
		a.waitForType("game", timeout);

		JsonObject undo = revert("game-undo", with(game, revision + 5), "a", 3L, "rev " + (revision + 5), changed);
		JsonArray snapshots = new JsonArray();
		JsonObject snapshot = new JsonObject();
		snapshot.addProperty("revision", changed);
		snapshot.add("before", before);
		snapshot.add("after", after);
		snapshots.add(snapshot);
		undo.add("snapshots", snapshots);
		send(a, undo);
		JsonObject own = a.waitForType("game", timeout);
		assertThat(own.get("ack").getAsLong()).isEqualTo(3);
		assertThat(revision(own)).isEqualTo(revision + 6);
		assertThat(field(own, "level")).isEqualTo(base.get("level").getAsInt());
		assertThat(field(own, "playerCount")).as("B's later changes stay").isEqualTo(5);
		assertThat(own.get("reverted")).isEqualTo(reverted(changed, revision + 6));
		assertThat(revision(b.waitForType("game", timeout))).isEqualTo(revision + 6);
	}

	/**
	 * The client's later update built on its undo ({@code builtOn: "seq N"}) diffs against the game it sent with
	 * the undo, so its own change is all that merges. An undo built on a rejected update is rejected too.
	 */
	@Test
	void anUpdateBuiltOnAnUndoMergesItsOwnChange() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();
		long changed = change(a, "a", 1L, with(base, revision + 1, "level", 4), "rev " + revision, b);
		change(b, "b", 1L, with(base, revision + 2, "level", 4, "playerCount", 3), "rev " + changed, a);

		// A undid locally from its own snapshot, which doesn't have B's change, and edits again before the echo
		JsonObject local = with(base, revision + 2);
		send(a, revert("game-undo", local, "a", 2L, "rev " + changed, changed));
		send(a, update("game", with(local, revision + 3, "round", 2), "a", 3L, "seq 2"));
		a.waitForType("game", timeout);
		JsonObject last = a.waitForType("game", timeout);
		assertThat(last.get("ack").getAsLong()).isEqualTo(3);
		assertThat(field(last, "round")).isEqualTo(2);
		assertThat(field(last, "level")).isEqualTo(base.get("level").getAsInt());
		assertThat(field(last, "playerCount")).as("B's change stays").isEqualTo(3);

		// a rejection carries forward to an undo built on it
		send(a, update("game", with(base, revision + 5, "playerCount", 4), "a", 4L, "rev " + changed));
		assertThat(a.waitForType("rejected", timeout).get("reason").getAsString()).isEqualTo("collision");
		send(a, revert("game-undo", local, "a", 5L, "seq 4", revision + 4));
		JsonObject carried = a.waitForType("rejected", timeout);
		assertThat(carried.get("seq").getAsLong()).isEqualTo(5);
		assertThat(carried.get("reason").getAsString()).isEqualTo("rejected-base");
	}

	/**
	 * A client without the fields keeps step 5's undo: its game-undo names the revision it returns to, merges
	 * like an update, and reaches the others as game-undo. A revert from a client with the fields reaches it as a
	 * plain game, and its next update, guessed to be built on that game, merges.
	 */
	@Test
	void aNonMurClientsUndoKeepsItsHandling() throws Exception {
		TestHandler today = connect(null);
		JsonObject base = today.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler a = connect("a");
		a.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject changed = with(base, revision + 1, "round", 2);
		send(today, update("game", changed, null, null, null));
		a.waitForType("game", timeout);
		JsonObject undo = update("game-undo", with(base, revision + 2), null, null, null);
		undo.addProperty("revision", revision);
		undo.addProperty("undolength", 1);
		send(today, undo);
		JsonObject toA = a.waitForType("game-undo", timeout);
		assertThat(toA.get("revision").getAsLong()).isEqualTo(revision);
		assertThat(revision(toA)).isEqualTo(revision + 2);
		assertThat(field(toA, "round")).isEqualTo(base.get("round").getAsInt());

		long level = change(a, "a", 1L, with(base, revision + 3, "level", 4), "rev " + (revision + 2), today);
		send(a, revert("game-undo", with(base, revision + 3), "a", 2L, "rev " + level, level));
		a.waitForType("game", timeout);
		JsonObject toToday = today.waitForType("game", timeout);
		assertThat(toToday.get("undoinfo")).isEqualTo(label("undo", String.valueOf(level)));
		assertThat(revision(toToday)).isEqualTo(revision + 4);

		send(today, update("game", with(toToday.getAsJsonObject("payload"), revision + 5, "playerCount", 3), null,
				null, null));
		assertThat(revision(a.waitForType("game", timeout))).isEqualTo(revision + 5);
		JsonObject stored = storedGame();
		assertThat(stored.get("playerCount").getAsInt()).isEqualTo(3);
		assertThat(stored.get("level").getAsInt()).isEqualTo(base.get("level").getAsInt());
	}

	/**
	 * An undo by revision needs a seq, and its fields must be valid; the error acknowledges the seq.
	 */
	@Test
	void invalidRevertsAreErrors() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();

		JsonObject noSeq = revert("game-undo", base, "a", 1L, null, revision);
		noSeq.remove("seq");
		send(a, noSeq);
		assertThat(a.waitForType("error", timeout).get("message").getAsString()).isEqualTo("'seq' missing");

		JsonObject invalid = update("game-undo", base, "a", 1L, "rev " + revision);
		invalid.addProperty("revert", "last");
		send(a, invalid);
		JsonObject error = a.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("invalid 'revert'");
		assertThat(error.get("ack").getAsLong()).isEqualTo(1);
		assertThat(storedGame().get("revision").getAsLong()).isEqualTo(revision);
	}

}
