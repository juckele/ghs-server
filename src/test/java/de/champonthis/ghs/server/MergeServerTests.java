package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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
	private final java.util.List<TestHandler> handlers = new java.util.ArrayList<>();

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

	@Test
	void requestGameAdvertisesMergingToNamedClients() throws Exception {
		JsonObject game = connect("a").waitForType("game", timeout);
		assertThat(game.get("mur").getAsInt()).isEqualTo(1);
		assertThat(game.get("ack").getAsLong()).isZero();

		JsonObject today = connect(null).waitForType("game", timeout);
		assertThat(today.has("mur")).as("a client without an id keeps today's protocol").isFalse();
		assertThat(today.has("ack")).isFalse();
	}

}
