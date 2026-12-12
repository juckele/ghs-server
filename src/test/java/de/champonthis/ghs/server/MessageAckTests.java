package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.TestUtils.TestHandler;

/**
 * The multi-user sync fields: clients name themselves ({@code client}) and number their updates ({@code seq}),
 * the server acknowledges the highest seq it handled ({@code ack}) on every message to such a client and ignores
 * resends. Clients that send none of the fields get the messages they get today.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class MessageAckTests {

	@LocalServerPort
	private int port;

	private RestClient restClient;
	private StandardWebSocketClient wsClient;
	private String wsUrl;
	private String code;

	private final int timeout = 5;
	private final int shortTimeout = 1;

	@BeforeEach
	void setUp() {
		wsUrl = "ws://localhost:" + port + "/";
		wsClient = new StandardWebSocketClient();
		code = "ack-" + UUID.randomUUID();
		restClient = RestClient.builder()
				.baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				})
				.build();
	}

	/** Connects and sends request-game naming the client. */
	private TestHandler connect(String client) throws Exception {
		TestHandler handler = new TestHandler();
		handler.session = wsClient.execute(handler, wsUrl).get(timeout, TimeUnit.SECONDS);
		JsonObject request = new JsonObject();
		request.addProperty("type", "request-game");
		request.addProperty("code", code);
		request.addProperty("client", client);
		send(handler, request);
		return handler;
	}

	private static void send(TestHandler handler, JsonObject message) throws IOException {
		handler.session.sendMessage(new TextMessage(message.toString()));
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

	private static JsonObject withRevision(JsonObject base, long revision, int round) {
		JsonObject game = base.deepCopy();
		game.addProperty("revision", revision);
		game.addProperty("round", round);
		return game;
	}

	private JsonObject storedGame() {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		return JsonParser.parseString(restGet(restClient, "/game", headers).getBody()).getAsJsonObject();
	}

	private JsonObject requestGame(TestHandler handler, String client) throws Exception {
		JsonObject request = new JsonObject();
		request.addProperty("type", "request-game");
		request.addProperty("code", code);
		if (client != null) {
			request.addProperty("client", client);
		}
		send(handler, request);
		JsonObject reply = handler.waitForType("game", timeout);
		assertThat(reply).as("request-game reply").isNotNull();
		return reply;
	}

	@Test
	void requestGameRepliesAcknowledgeANamedClient() throws Exception {
		TestHandler a = connect("a");
		JsonObject game = a.waitForType("game", timeout);
		assertThat(game.get("ack").getAsLong()).as("nothing handled yet").isZero();
		assertThat(game.has("mur")).as("the server doesn't merge with the switch off").isFalse();
		JsonObject permissions = a.waitForType("permissions", timeout);
		assertThat(permissions.get("ack").getAsLong()).isZero();

		long revision = game.getAsJsonObject("payload").get("revision").getAsLong();
		send(a, update("game", withRevision(game.getAsJsonObject("payload"), revision + 1, 2), "a", 1L,
				"rev " + revision));
		assertThat(requestGame(a, "a").get("ack").getAsLong()).isEqualTo(1);

		// a reconnect keeps the numbering
		a.session.close();
		TestHandler again = connect("a");
		assertThat(again.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(1);
		again.session.close();
	}

	@Test
	void broadcastsCarryEachClientsOwnAck() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		TestHandler today = connectAndRequestGame(code, wsClient, wsUrl);
		today.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(a, update("game", withRevision(base, revision + 1, 2), "a", 1L, "rev " + revision));
		assertThat(b.waitForType("game", timeout).get("ack").getAsLong()).as("B's own ack").isZero();
		assertThat(today.waitForType("game", timeout).has("ack")).isFalse();
		send(a, update("game", withRevision(base, revision + 2, 3), "a", 2L, "seq 1"));
		assertThat(b.waitForType("game", timeout).get("ack").getAsLong()).isZero();
		assertThat(today.waitForType("game", timeout).has("ack")).isFalse();

		send(b, update("game", withRevision(base, revision + 3, 4), "b", 1L, "rev " + (revision + 2)));
		JsonObject toA = a.waitForType("game", timeout);
		assertThat(toA.get("ack").getAsLong()).as("A's own ack").isEqualTo(2);
		assertThat(toA.getAsJsonObject("payload").get("round").getAsInt()).isEqualTo(4);
		assertThat(today.waitForType("game", timeout).has("ack")).isFalse();
		assertThat(requestGame(b, "b").get("ack").getAsLong()).isEqualTo(1);

		a.session.close();
		b.session.close();
		today.session.close();
	}

	@Test
	void errorsAcknowledgeTheRejectedSeq() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();
		send(a, update("game", withRevision(base, revision + 2, 2), "a", 1L, "rev " + revision));
		assertThat(requestGame(a, "a").get("ack").getAsLong()).isEqualTo(1);

		// the revision rule is unchanged: a lower revision is rejected
		send(a, update("game", withRevision(base, revision + 1, 3), "a", 2L, "rev " + revision));
		JsonObject error = a.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("invalid revision");
		assertThat(error.get("ack").getAsLong()).isEqualTo(2);

		JsonObject noPayload = update("game", null, "a", 3L, "seq 2");
		send(a, noPayload);
		error = a.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("'payload' missing");
		assertThat(error.get("ack").getAsLong()).isEqualTo(3);

		// rejected before the game is known
		JsonObject unknownGame = update("game", withRevision(base, revision + 3, 4), "a", 4L, "seq 3");
		unknownGame.addProperty("code", "unknown-" + UUID.randomUUID());
		send(a, unknownGame);
		error = a.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).startsWith("Invalid game code");
		assertThat(error.get("ack").getAsLong()).isEqualTo(4);

		assertThat(storedGame().get("round").getAsInt()).isEqualTo(2);
		a.session.close();
	}

	@Test
	void invalidFieldsAreRejected() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();

		JsonObject message = update("game", withRevision(base, revision + 1, 2), "a", null, "rev " + revision);
		message.addProperty("seq", "one");
		send(a, message);
		JsonObject error = a.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("invalid 'seq'");
		assertThat(error.get("ack").getAsLong()).isZero();

		send(a, update("game", withRevision(base, revision + 1, 2), "a", 1L, "revision " + revision));
		assertThat(a.waitForType("error", timeout).get("message").getAsString()).isEqualTo("invalid 'builtOn'");

		send(a, update("game", withRevision(base, revision + 1, 2), null, 1L, null));
		assertThat(a.waitForType("error", timeout).get("message").getAsString()).isEqualTo("'client' missing");

		assertThat(storedGame().get("revision").getAsLong()).isEqualTo(revision);
		a.session.close();
	}

	@Test
	void resendsAreIgnoredAndAcknowledged() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(a, update("game", withRevision(base, revision + 1, 2), "a", 1L, "rev " + revision));
		assertThat(b.waitForType("game", timeout)).isNotNull();

		// the same seq again, with a revision today's rule would accept
		send(a, update("game", withRevision(base, revision + 2, 3), "a", 1L, "rev " + revision));
		JsonObject reply = a.waitForType("game", timeout);
		assertThat(reply).as("the resend is acknowledged").isNotNull();
		assertThat(reply.get("ack").getAsLong()).isEqualTo(1);
		assertThat(reply.getAsJsonObject("payload").get("round").getAsInt()).as("the current game").isEqualTo(2);
		assertThat(reply.has("undoinfo")).isFalse();
		assertThat(b.waitForType("game", shortTimeout)).as("nothing to broadcast").isNull();

		// so are resent undos and redos
		send(a, update("game-undo", withRevision(base, revision + 2, 1), "a", 1L, "rev " + revision));
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(1);
		assertThat(b.waitForType("game-undo", shortTimeout)).isNull();

		// and resends of a rejected update
		send(a, update("game", withRevision(base, revision, 4), "a", 2L, "seq 1"));
		assertThat(a.waitForType("error", timeout).get("ack").getAsLong()).isEqualTo(2);
		send(a, update("game", withRevision(base, revision, 4), "a", 2L, "seq 1"));
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(2);

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 1);
		assertThat(stored.get("round").getAsInt()).isEqualTo(2);

		// the seq is per client: B's seq 1 is new
		send(b, update("game", withRevision(base, revision + 2, 5), "b", 1L, "rev " + (revision + 1)));
		assertThat(a.waitForType("game", timeout).getAsJsonObject("payload").get("round").getAsInt()).isEqualTo(5);

		a.session.close();
		b.session.close();
	}

	@Test
	void sameRevisionUpdateIsStillDroppedSilently() throws Exception {
		TestHandler a = connect("a");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connect("b");
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		send(a, update("game", withRevision(base, revision + 1, 2), "a", 1L, "rev " + revision));
		assertThat(b.waitForType("game", timeout)).isNotNull();

		JsonObject fromB = withRevision(base, revision + 1, 3);
		send(b, update("game", fromB, "b", 1L, "rev " + revision));
		assertThat(a.waitForType("game", timeout).get("ack").getAsLong()).isEqualTo(1);
		assertThat(b.waitForType("error", shortTimeout)).as("no error, as today").isNull();
		assertThat(storedGame().get("round").getAsInt()).isEqualTo(2);

		// handled all the same
		assertThat(requestGame(b, "b").get("ack").getAsLong()).isEqualTo(1);

		a.session.close();
		b.session.close();
	}

	@Test
	void clientsWithoutFieldsGetNoAck() throws Exception {
		TestHandler today = connectAndRequestGame(code, wsClient, wsUrl);
		JsonObject game = today.waitForType("game", timeout);
		assertThat(game.has("ack")).isFalse();
		assertThat(today.waitForType("permissions", timeout).has("ack")).isFalse();

		JsonObject base = game.getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();
		send(today, update("game", withRevision(base, revision - 1, 2), null, null, null));
		JsonObject error = today.waitForType("error", timeout);
		assertThat(error.get("message").getAsString()).isEqualTo("invalid revision");
		assertThat(error.has("ack")).isFalse();

		JsonObject ping = new JsonObject();
		ping.addProperty("type", "ping");
		ping.addProperty("code", code);
		send(today, ping);
		assertThat(today.waitForType("ping", timeout).has("ack")).isFalse();

		today.session.close();
	}

}
