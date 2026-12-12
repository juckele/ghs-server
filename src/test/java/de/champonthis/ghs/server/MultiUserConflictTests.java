package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static de.champonthis.ghs.server.TestUtils.sendGameUpdate;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.TestUtils.TestHandler;

/**
 * How the server should treat clients that change the same game at the same time.
 * With the merge switch off this fails: the server keeps one whole game per code, takes
 * any update with a higher revision, and drops an update with the current revision
 * without telling its sender. With it on, as here, the server merges each update into
 * the current game state. The client-side scenarios are in the client repository,
 * e2e/multiuser.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ghs-server.merge=true")
@ActiveProfiles("test")
class MultiUserConflictTests {

	@LocalServerPort
	private int port;

	private RestClient restClient;
	private StandardWebSocketClient wsClient;
	private String wsUrl;

	private final int timeout = 5;

	@BeforeEach
	void setUp() {
		wsUrl = "ws://localhost:" + port + "/";
		wsClient = new StandardWebSocketClient();
		restClient = RestClient.builder()
				.baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				})
				.build();
	}

	/**
	 * ghs-server#43: two clients on the same revision each send a change. The first is
	 * stored; the second has the same revision as the stored game, so the server keeps
	 * the stored game, tells nobody, and the second player's change is gone. The sender
	 * must at least hear that its change was not applied.
	 */
	@Test
	void concurrentUpdateOnSameRevisionIsNotDroppedSilently() throws Exception {
		String code = "conflict-" + UUID.randomUUID();
		TestHandler a = connectAndRequestGame(code, wsClient, wsUrl);
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		TestHandler b = connectAndRequestGame(code, wsClient, wsUrl);
		b.waitForType("game", timeout);
		long revision = base.get("revision").getAsLong();

		JsonObject fromA = base.deepCopy();
		fromA.addProperty("revision", revision + 1);
		fromA.addProperty("round", 2);
		sendGameUpdate(a.session, code, fromA);
		assertThat(b.waitForType("game", timeout)).as("B receives A's change").isNotNull();

		JsonObject fromB = base.deepCopy();
		fromB.addProperty("revision", revision + 1);
		fromB.addProperty("level", 4);
		sendGameUpdate(b.session, code, fromB);
		Thread.sleep(300);

		JsonObject stored = storedGame(code);
		boolean applied = stored.get("level").getAsInt() == 4;
		JsonObject error = applied ? null : b.waitForType("error", timeout);
		assertThat(applied || error != null)
				.as("B's change is either stored or B is told it was not (stored level %s, round %s)",
						stored.get("level"), stored.get("round"))
				.isTrue();

		a.session.close();
		b.session.close();
	}

	private JsonObject storedGame(String code) {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		return JsonParser.parseString(restGet(restClient, "/game", headers).getBody()).getAsJsonObject();
	}
}
