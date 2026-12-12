package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static de.champonthis.ghs.server.TestUtils.restPost;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
 * The server merge of the multi-user resilience design, with the switch {@code ghs-server.merge} on.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ghs-server.merge=true")
@ActiveProfiles("test")
class MergeServerTests {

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
		code = "merge-" + UUID.randomUUID();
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

	private static JsonArray label(String... info) {
		JsonArray label = new JsonArray();
		for (String value : info) {
			label.add(value);
		}
		return label;
	}

	// the game with a revision and the given top-level fields set
	private static JsonObject with(JsonObject base, long revision, Object... fields) {
		JsonObject game = base.deepCopy();
		game.addProperty("revision", revision);
		for (int i = 0; i < fields.length; i += 2) {
			Object value = fields[i + 1];
			if (value instanceof Number number) {
				game.addProperty((String) fields[i], number);
			} else {
				game.addProperty((String) fields[i], (String) value);
			}
		}
		return game;
	}

	private static long revision(JsonObject message) {
		return message.getAsJsonObject("payload").get("revision").getAsLong();
	}

	private static int field(JsonObject message, String field) {
		return message.getAsJsonObject("payload").get(field).getAsInt();
	}

	private JsonObject createPermissions(TestHandler admin, String restrictedCode, boolean level) throws Exception {
		JsonObject permissions = new JsonObject();
		for (String permission : new String[] { "round", "scenario", "characters", "monsters", "elements",
				"lootDeck", "attackModifiers", "party" }) {
			permissions.addProperty(permission, true);
		}
		permissions.addProperty("level", level);
		JsonObject payload = new JsonObject();
		payload.addProperty("code", restrictedCode);
		payload.add("permissions", permissions);
		JsonObject message = new JsonObject();
		message.addProperty("type", "permissions");
		message.addProperty("code", code);
		message.add("payload", payload);
		send(admin, message);
		Thread.sleep(200);
		return permissions;
	}

	@Test
	void requestGameAdvertisesMergingToNamedClients() throws Exception {
		JsonObject game = connect("a").waitForType("game", timeout);
		assertThat(game.get("mur").getAsInt()).isEqualTo(1);
		assertThat(game.get("ack").getAsLong()).isZero();

		JsonObject today = connect(null).waitForType("game", timeout);
		assertThat(today.has("mur")).as("a client without an id keeps today's protocol").isFalse();
		assertThat(today.has("ack")).isFalse();
	}

	/**
	 * Two updates built on the same revision, to different collision groups, both land, each as its own revision.
	 * Every client gets every revision, the sender included, each with its own ack and the change's undoinfo.
	 */
	@Test
	void crossingEditsBothLandAndEveryClientGetsEveryRevision() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		TestHandler today = connect(null);
		today.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject fromB = update("game", with(base, revision + 1, "level", 4), "b", 1L, "rev " + revision);
		fromB.add("undoinfo", label("setLevel", "4"));
		send(b, fromB);
		// stored before A's update arrives, which A built without it
		JsonObject ownToB = b.waitForType("game", timeout);
		JsonObject fromA = update("game", with(base, revision + 1, "round", 2), "a", 1L, "rev " + revision);
		fromA.add("undoinfo", label("nextRound"));
		send(a, fromA);

		JsonObject bToA = a.waitForType("game", timeout);
		assertThat(revision(bToA)).isEqualTo(revision + 1);
		assertThat(bToA.get("ack").getAsLong()).as("A's own ack, its update not handled yet").isZero();
		assertThat(bToA.get("undoinfo")).isEqualTo(label("setLevel", "4"));
		JsonObject ownToA = a.waitForType("game", timeout);
		assertThat(revision(ownToA)).isEqualTo(revision + 2);
		assertThat(ownToA.get("ack").getAsLong()).isEqualTo(1);
		assertThat(ownToA.get("undoinfo")).isEqualTo(label("nextRound"));
		assertThat(field(ownToA, "level")).isEqualTo(4);
		assertThat(field(ownToA, "round")).isEqualTo(2);

		assertThat(revision(ownToB)).isEqualTo(revision + 1);
		assertThat(ownToB.get("ack").getAsLong()).isEqualTo(1);
		JsonObject aToB = b.waitForType("game", timeout);
		assertThat(revision(aToB)).isEqualTo(revision + 2);
		assertThat(aToB.get("ack").getAsLong()).isEqualTo(1);

		assertThat(revision(today.waitForType("game", timeout))).isEqualTo(revision + 1);
		JsonObject toToday = today.waitForType("game", timeout);
		assertThat(revision(toToday)).isEqualTo(revision + 2);
		assertThat(toToday.has("ack")).isFalse();

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 2);
		assertThat(stored.get("level").getAsInt()).isEqualTo(4);
		assertThat(stored.get("round").getAsInt()).isEqualTo(2);
	}

	/**
	 * The design's crossing edit: A's second update is built on its first, so its change is only its own second
	 * step, and B's change built on the same revision as A's first survives.
	 */
	@Test
	void anUpdateBuiltOnTheClientsOwnUpdateMergesOnlyItsChange() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(b, update("game", with(base, revision + 1, "level", 4), "b", 1L, "rev " + revision));
		b.waitForType("game", timeout);
		JsonObject first = with(base, revision + 1, "round", 2);
		send(a, update("game", first, "a", 1L, "rev " + revision));
		send(a, update("game", with(first, revision + 2, "round", 3), "a", 2L, "seq 1"));

		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isZero();
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(1);
		JsonObject last = a.waitForType("game", timeout);
		assertThat(last.get("ack").getAsLong()).isEqualTo(2);
		assertThat(revision(last)).isEqualTo(revision + 3);
		assertThat(field(last, "round")).isEqualTo(3);
		assertThat(field(last, "level")).as("B's change survives A's second update").isEqualTo(4);
		assertThat(storedGame().get("level").getAsInt()).isEqualTo(4);
	}

	/**
	 * Two changes to the same collision group: the later is rejected. Its sender gets a rejected message naming
	 * its seq and the group, then the current game, both acknowledging it. The others get nothing.
	 */
	@Test
	void aCollisionIsRejectedWithItsGroupsThenTheCurrentGame() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(a, update("game", with(base, revision + 1, "round", 2), "a", 1L, "rev " + revision));
		b.waitForType("game", timeout);
		a.waitForType("game", timeout);
		send(b, update("game", with(base, revision + 1, "round", 5), "b", 1L, "rev " + revision));

		JsonObject rejected = b.waitForType("rejected", timeout);
		assertThat(rejected).isNotNull();
		assertThat(rejected.get("seq").getAsLong()).isEqualTo(1);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("collision");
		assertThat(rejected.getAsJsonArray("groups")).containsExactly(new JsonPrimitive("turn"));
		assertThat(rejected.get("ack").getAsLong()).isEqualTo(1);
		JsonObject current = b.waitForType("game", timeout);
		assertThat(current.get("ack").getAsLong()).isEqualTo(1);
		assertThat(revision(current)).isEqualTo(revision + 1);
		assertThat(field(current, "round")).isEqualTo(2);
		assertThat(current.has("undoinfo")).isFalse();
		assertThat(a.waitForType("game", shortTimeout)).as("nothing to broadcast").isNull();
		assertThat(storedGame().get("round").getAsInt()).isEqualTo(2);
	}

	/**
	 * Every later update built on a rejected one, through seq bases, is rejected too. An update built on a
	 * revision again merges.
	 */
	@Test
	void aRejectionCarriesForward() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(a, update("game", with(base, revision + 1, "round", 2), "a", 1L, "rev " + revision));
		b.waitForType("game", timeout);
		JsonObject rejected = with(base, revision + 1, "round", 5);
		send(b, update("game", rejected, "b", 1L, "rev " + revision));
		JsonObject second = with(rejected, revision + 2, "level", 4);
		send(b, update("game", second, "b", 2L, "seq 1"));
		send(b, update("game", with(second, revision + 3, "playerCount", 3), "b", 3L, "seq 2"));

		assertThat(b.waitForType("rejected", timeout).get("reason").getAsString()).isEqualTo("collision");
		for (long seq = 2; seq <= 3; seq++) {
			JsonObject carried = b.waitForType("rejected", timeout);
			assertThat(carried.get("seq").getAsLong()).isEqualTo(seq);
			assertThat(carried.get("reason").getAsString()).isEqualTo("rejected-base");
			assertThat(carried.has("groups")).isFalse();
			assertThat(carried.get("ack").getAsLong()).isEqualTo(seq);
		}
		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 1);
		assertThat(stored.get("level").getAsInt()).isNotEqualTo(4);

		send(b, update("game", with(stored, revision + 2, "level", 4), "b", 4L, "rev " + (revision + 1)));
		Thread.sleep(300);
		assertThat(storedGame().get("level").getAsInt()).isEqualTo(4);
	}

	/**
	 * A client the server has no record of, after a restart or a day without updates, that sends a seq past 1:
	 * the server can't tell whether it already landed, so it rejects it as not confirmed.
	 */
	@Test
	void anUpdateFromAClientTheServerLostIsNotConfirmed() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();

		send(a, update("game", with(base, revision + 1, "round", 2), "a", 5L, "rev " + revision));
		JsonObject rejected = a.waitForType("rejected", timeout);
		assertThat(rejected.get("seq").getAsLong()).isEqualTo(5);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("not-confirmed");
		assertThat(rejected.get("ack").getAsLong()).isEqualTo(5);
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(5);
		assertThat(storedGame().get("revision").getAsLong()).isEqualTo(revision);

		// from here on the client is known again
		send(a, update("game", with(base, revision + 1, "round", 3), "a", 6L, "rev " + revision));
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(6);
		assertThat(storedGame().get("round").getAsInt()).isEqualTo(3);
	}

	/**
	 * A base the server doesn't hold is rejected, unless the client sends it along.
	 */
	@Test
	void anUnknownBaseIsRejectedUnlessTheClientSendsIt() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();

		send(a, update("game", with(base, revision + 1, "round", 2), "a", 1L, "rev " + (revision + 50)));
		JsonObject rejected = a.waitForType("rejected", timeout);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("unknown-base");
		a.waitForType("game", timeout);

		JsonObject withBase = update("game", with(base, revision + 1, "round", 2), "a", 2L,
				"rev " + (revision + 50));
		withBase.add("base", base);
		send(a, withBase);
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(2);
		assertThat(storedGame().get("round").getAsInt()).isEqualTo(2);

		// an update built on an update of its own the server never saw
		send(a, update("game", with(base, revision + 2, "level", 3), "a", 3L, "seq 99"));
		assertThat(a.waitForType("rejected", timeout).get("reason").getAsString()).isEqualTo("unknown-base");
	}

	/**
	 * A resend of an update already handled is only acknowledged, merged or rejected alike.
	 */
	@Test
	void resendsAreOnlyAcknowledged() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject first = update("game", with(base, revision + 1, "round", 2), "a", 1L, "rev " + revision);
		send(a, first);
		a.waitForType("game", timeout);
		b.waitForType("game", timeout);
		send(a, first);
		JsonObject reply = a.waitForType("game", timeout);
		assertThat(reply.get("ack").getAsLong()).isEqualTo(1);
		assertThat(revision(reply)).isEqualTo(revision + 1);
		assertThat(b.waitForType("game", shortTimeout)).isNull();
		assertThat(storedGame().get("revision").getAsLong()).isEqualTo(revision + 1);
	}

	/**
	 * Undos and redos merge like updates: the others get them as game-undo and game-redo, as before, the sender
	 * gets the merged game as a plain game, without a label, its own undo and redo stacks having moved already.
	 */
	@Test
	void undosMergeAndTheSenderGetsAPlainGame() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject changed = with(base, revision + 1, "round", 2);
		send(a, update("game", changed, "a", 1L, "rev " + revision));
		b.waitForType("game", timeout);
		a.waitForType("game", timeout);
		// B changes something else while A undoes its change
		send(b, update("game", with(changed, revision + 2, "level", 4), "b", 1L, "rev " + (revision + 1)));
		b.waitForType("game", timeout);
		JsonObject undo = update("game-undo", with(base, revision + 2), "a", 2L, "rev " + (revision + 1));
		undo.add("undoinfo", label("nextRound"));
		undo.addProperty("revision", revision);
		undo.addProperty("undolength", 1);
		send(a, undo);

		a.waitForType("game", timeout);
		JsonObject own = a.waitForType("game", timeout);
		assertThat(own.get("ack").getAsLong()).isEqualTo(2);
		assertThat(own.has("undoinfo")).isFalse();
		assertThat(field(own, "round")).isEqualTo(base.get("round").getAsInt());
		assertThat(field(own, "level")).as("B's change survives the undo").isEqualTo(4);
		JsonObject toB = b.waitForType("game-undo", timeout);
		assertThat(toB.get("revision").getAsLong()).isEqualTo(revision);
		assertThat(toB.get("undoinfo")).isEqualTo(label("nextRound"));
		assertThat(revision(toB)).isEqualTo(revision + 3);
	}

	/**
	 * The design's non-MUR crossing: a client without the fields builds on a revision while another client's
	 * change crosses it. The server guesses its base from the update's revision, merges, and sends it the merged
	 * game labelled with the other client's change, which it hadn't logged.
	 */
	@Test
	void aNonMurUpdateMergedWithOthersGetsTheMergedGameLabelledWithTheirChange() throws Exception {
		TestHandler today = connect(null);
		JsonObject base = today.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject fromB = update("game", with(base, revision + 1, "level", 4), "b", 1L, "rev " + revision);
		fromB.add("undoinfo", label("setLevel", "4"));
		send(b, fromB);
		assertThat(revision(today.waitForType("game", timeout))).as("crossing on its way").isEqualTo(revision + 1);
		JsonObject fromToday = update("game", with(base, revision + 1, "round", 2), null, null, null);
		fromToday.add("undoinfo", label("nextRound"));
		send(today, fromToday);

		JsonObject merged = today.waitForType("game", timeout);
		assertThat(revision(merged)).isEqualTo(revision + 2);
		assertThat(merged.get("undoinfo")).isEqualTo(label("setLevel", "4"));
		assertThat(field(merged, "level")).isEqualTo(4);
		assertThat(field(merged, "round")).isEqualTo(2);
		assertThat(merged.has("ack")).isFalse();
		JsonObject toB = b.waitForType("game", timeout);
		toB = b.waitForType("game", timeout);
		assertThat(revision(toB)).isEqualTo(revision + 2);
		assertThat(toB.get("undoinfo")).isEqualTo(label("nextRound"));
	}

	/**
	 * A client without the fields whose update merged without others' changes gets nothing back, as before.
	 * Its next update is built on its last.
	 */
	@Test
	void aNonMurUpdateMergedAloneGetsNothingBack() throws Exception {
		TestHandler today = connect(null);
		JsonObject base = today.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler other = connect(null);
		other.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject first = with(base, revision + 1, "round", 2);
		send(today, update("game", first, null, null, null));
		assertThat(other.waitForType("game", timeout)).isNotNull();
		send(today, update("game", with(first, revision + 2, "level", 4), null, null, null));
		assertThat(other.waitForType("game", timeout)).isNotNull();
		assertThat(today.waitForType("game", shortTimeout)).isNull();
		assertThat(today.waitForType("error", shortTimeout)).isNull();

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 2);
		assertThat(stored.get("round").getAsInt()).isEqualTo(2);
		assertThat(stored.get("level").getAsInt()).isEqualTo(4);
	}

	/**
	 * A client without the fields whose update collides gets invalid revision, which makes it undo its last step,
	 * then the current game.
	 */
	@Test
	void aNonMurCollisionGetsInvalidRevisionThenTheGame() throws Exception {
		TestHandler today = connect(null);
		JsonObject base = today.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(b, update("game", with(base, revision + 1, "round", 3), "b", 1L, "rev " + revision));
		today.waitForType("game", timeout);
		send(today, update("game", with(base, revision + 1, "round", 2), null, null, null));

		JsonObject error = today.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("invalid revision");
		JsonObject current = today.waitForType("game", timeout);
		assertThat(field(current, "round")).isEqualTo(3);
		assertThat(storedGame().get("round").getAsInt()).isEqualTo(3);
	}

	/**
	 * The permission checks look at the client's change, not at the whole game: a restricted code's update built
	 * before someone else changed a field it may not change still merges, and its own change to that field is
	 * rejected, as a rejection for a client with the fields and as the error for one without.
	 */
	@Test
	void permissionsAreCheckedOnTheClientsChange() throws Exception {
		String restrictedCode = "restricted-" + UUID.randomUUID();
		TestHandler admin = connect("admin");
		JsonObject base = admin.waitForType("game", timeout).getAsJsonObject("payload");
		createPermissions(admin, restrictedCode, false);
		long revision = base.get("revision").getAsLong();

		TestHandler restricted = new TestHandler();
		restricted.session = wsClient.execute(restricted, wsUrl).get(timeout, TimeUnit.SECONDS);
		handlers.add(restricted);
		JsonObject request = new JsonObject();
		request.addProperty("type", "request-game");
		request.addProperty("code", restrictedCode);
		request.addProperty("client", "restricted");
		send(restricted, request);
		restricted.waitForType("game", timeout);

		send(admin, update("game", with(base, revision + 1, "level", 5), "admin", 1L, "rev " + revision));
		restricted.waitForType("game", timeout);

		JsonObject roundOnly = update("game", with(base, revision + 1, "round", 2), "restricted", 1L,
				"rev " + revision);
		roundOnly.addProperty("code", restrictedCode);
		send(restricted, roundOnly);
		JsonObject merged = restricted.waitForType("game", timeout);
		assertThat(merged.get("ack").getAsLong()).isEqualTo(1);
		assertThat(field(merged, "round")).isEqualTo(2);
		assertThat(field(merged, "level")).isEqualTo(5);

		JsonObject level = update("game", with(merged.getAsJsonObject("payload"), revision + 3, "level", 6),
				"restricted", 2L, "rev " + revision(merged));
		level.addProperty("code", restrictedCode);
		send(restricted, level);
		JsonObject rejected = restricted.waitForType("rejected", timeout);
		assertThat(rejected.get("reason").getAsString()).isEqualTo("permission");
		assertThat(rejected.get("message").getAsString()).isEqualTo("Permission(s) missing: level");
		assertThat(storedGame().get("level").getAsInt()).isEqualTo(5);

		TestHandler restrictedToday = connectAndRequestGame(restrictedCode, wsClient, wsUrl);
		handlers.add(restrictedToday);
		JsonObject current = restrictedToday.waitForType("game", timeout).getAsJsonObject("payload");
		JsonObject levelToday = update("game", with(current, current.get("revision").getAsLong() + 1, "level", 6),
				null, null, null);
		levelToday.addProperty("code", restrictedCode);
		send(restrictedToday, levelToday);
		JsonObject error = restrictedToday.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("Permission(s) missing: level");
	}

	/**
	 * Fields the server doesn't model survive the merge, play time updates and the initiative endpoint.
	 */
	@Test
	void fieldsTheServerDoesntModelSurvive() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();
		JsonObject withCharacter = base.deepCopy();
		JsonObject character = TestUtils.buildMinimalCharacter();
		character.addProperty("futureCharacterField", "kept");
		withCharacter.getAsJsonArray("characters").add(character);

		send(a, update("game", with(withCharacter, revision + 1, "futureField", "kept"), "a", 1L,
				"rev " + revision));
		a.waitForType("game", timeout);

		JsonObject playTime = new JsonObject();
		playTime.addProperty("type", "game-update");
		playTime.addProperty("code", code);
		playTime.add("payload", with(base, revision + 1, "playSeconds", 42));
		send(a, playTime);
		Thread.sleep(300);

		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		headers.setContentType(MediaType.APPLICATION_JSON);
		JsonObject initiative = new JsonObject();
		initiative.addProperty("playerNumber", 1);
		initiative.addProperty("initiative", 30);
		assertThat(restPost(restClient, "/game/initiative", initiative.toString(), headers).getStatusCode())
				.isEqualTo(HttpStatus.OK);

		JsonObject stored = storedGame();
		assertThat(stored.get("futureField").getAsString()).isEqualTo("kept");
		assertThat(stored.get("playSeconds").getAsLong()).isEqualTo(42);
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 2);
		JsonObject storedCharacter = stored.getAsJsonArray("characters").get(0).getAsJsonObject();
		assertThat(storedCharacter.get("futureCharacterField").getAsString()).isEqualTo("kept");
		assertThat(storedCharacter.get("initiative").getAsInt()).isEqualTo(30);
	}

	/**
	 * POST /game merges too. Its base is the revision before the update's, so a change built on an older
	 * revision merges with what landed since, and one that collides answers 409 Conflict naming the groups.
	 */
	@Test
	void restUpdatesMergeAndConflictsAnswer409() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();
		send(a, update("game", with(base, revision + 1, "level", 4), "a", 1L, "rev " + revision));
		a.waitForType("game", timeout);

		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		headers.setContentType(MediaType.APPLICATION_JSON);
		JsonObject body = new JsonObject();
		body.add("game", with(base, revision + 1, "round", 2));
		body.add("undoinfo", label("nextRound"));
		ResponseEntity<String> merged = restPost(restClient, "/game", body.toString(), headers);
		assertThat(merged.getStatusCode()).isEqualTo(HttpStatus.OK);
		JsonObject mergedGame = JsonParser.parseString(merged.getBody()).getAsJsonObject();
		assertThat(mergedGame.get("revision").getAsLong()).isEqualTo(revision + 2);
		assertThat(mergedGame.get("level").getAsInt()).isEqualTo(4);
		assertThat(mergedGame.get("round").getAsInt()).isEqualTo(2);
		JsonObject toA = a.waitForType("game", timeout);
		assertThat(toA.get("undoinfo")).isEqualTo(label("nextRound"));
		assertThat(toA.get("ack").getAsLong()).isEqualTo(1);

		body.add("game", with(base, revision + 1, "level", 7));
		ResponseEntity<String> conflict = restPost(restClient, "/game", body.toString(), headers);
		assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(JsonParser.parseString(conflict.getBody()).getAsJsonObject().get("reason").getAsString())
				.isEqualTo("collision: value:party/level");
		assertThat(storedGame().get("level").getAsInt()).isEqualTo(4);

		// builtOn names the base explicitly
		body.add("game", with(base, revision + 100, "playerCount", 3));
		body.addProperty("builtOn", "rev " + revision);
		assertThat(restPost(restClient, "/game", body.toString(), headers).getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(storedGame().get("playerCount").getAsInt()).isEqualTo(3);
	}

}
