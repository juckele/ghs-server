package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import com.google.gson.JsonObject;

import de.champonthis.ghs.server.TestUtils.TestHandler;

/**
 * With the default minimum API version 0 clients without a version are
 * handled as before, all replies state the server's API version.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApiVersionServerTests {

	@LocalServerPort
	private int port;

	private RestClient restClient;
	private StandardWebSocketClient wsClient;
	private String wsUrl;
	private String gameCode;

	@BeforeEach
	void setUp() {
		wsUrl = "ws://localhost:" + port + "/";
		wsClient = new StandardWebSocketClient();
		gameCode = "api-" + UUID.randomUUID();
		restClient = RestClient.builder().baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				}).build();
	}

	@Test
	void messagesWithoutApiAreHandledAndRepliesCarryApiVersion() throws Exception {
		TestHandler handler = connectAndRequestGame(gameCode, wsClient, wsUrl);

		JsonObject game = handler.waitForType("game", 5);
		assertThat(game).isNotNull();
		assertThat(game.get("apiVersion").getAsString()).isEqualTo("1.4.0");
		assertThat(game.get("serverVersion").getAsString()).isEqualTo("test");
		assertThat(handler.waitForType("permissions", 5).get("apiVersion").getAsString()).isEqualTo("1.4.0");

		JsonObject ping = new JsonObject();
		ping.addProperty("type", "ping");
		ping.addProperty("code", gameCode);
		handler.session.sendMessage(new TextMessage(ping.toString()));
		assertThat(handler.waitForType("ping", 5).get("apiVersion").getAsString()).isEqualTo("1.4.0");

		JsonObject invalid = new JsonObject();
		invalid.addProperty("type", "unknown");
		invalid.addProperty("code", gameCode);
		handler.session.sendMessage(new TextMessage(invalid.toString()));
		JsonObject error = handler.waitForType("error", 5);
		assertThat(error.get("message").getAsString()).isEqualTo("invalid message type");
		assertThat(error.get("apiVersion").getAsString()).isEqualTo("1.4.0");
		assertThat(error.has("reason")).isFalse();

		assertThat(handler.session.isOpen()).isTrue();
		handler.session.close();
	}

	@Test
	void broadcastsCarryApiVersion() throws Exception {
		TestHandler first = connectAndRequestGame(gameCode, wsClient, wsUrl);
		first.waitForType("game", 5);
		TestHandler second = connectAndRequestGame(gameCode, wsClient, wsUrl);
		second.waitForType("game", 5);

		JsonObject settings = new JsonObject();
		settings.addProperty("type", "settings");
		settings.addProperty("code", gameCode);
		settings.add("payload", new JsonObject());
		second.session.sendMessage(new TextMessage(settings.toString()));
		assertThat(first.waitForType("settings", 5).get("apiVersion").getAsString()).isEqualTo("1.4.0");

		first.session.close();
		second.session.close();
	}

	@Test
	void restWithoutHeaderIsHandledAndCarriesVersions() {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, gameCode);
		ResponseEntity<String> response = restGet(restClient, "/game", headers);
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(response.getHeaders().getFirst("X-GHS-API")).isEqualTo("1.4.0");
		assertThat(response.getHeaders().getFirst("X-GHS-Min-API")).isEqualTo("0.0.0");
	}

	@Test
	void socketStaysOpenWithoutApi() throws Exception {
		TestHandler handler = connectAndRequestGame(gameCode, wsClient, wsUrl);
		assertThat(handler.waitForType("game", 5)).isNotNull();
		assertThat(handler.closed.isDone()).isFalse();
		handler.session.close();
		assertThat(handler.closed.get(5, TimeUnit.SECONDS)).isNotNull();
	}

}
