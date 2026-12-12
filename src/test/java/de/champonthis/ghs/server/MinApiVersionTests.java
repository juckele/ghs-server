package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.restGet;
import static de.champonthis.ghs.server.TestUtils.restPost;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.TestUtils.TestHandler;
import de.champonthis.ghs.server.businesslogic.Manager;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ghs-server.minApiVersion=1.5.0")
@ActiveProfiles("test")
class MinApiVersionTests {

	private static final String MESSAGE = "This server needs a newer version of Gloomhaven Secretariat. Update the app, then connect again.";

	@LocalServerPort
	private int port;

	@Autowired
	private Manager manager;

	private RestClient restClient;
	private StandardWebSocketClient wsClient;
	private String gameCode;

	@BeforeEach
	void setUp() {
		wsClient = new StandardWebSocketClient();
		gameCode = "min-api-" + UUID.randomUUID();
		restClient = RestClient.builder().baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				}).build();
	}

	private TestHandler requestGame(String api) throws Exception {
		TestHandler handler = new TestHandler();
		handler.session = wsClient.execute(handler, "ws://localhost:" + port + "/").get(5, TimeUnit.SECONDS);
		JsonObject message = new JsonObject();
		message.addProperty("type", "request-game");
		message.addProperty("code", gameCode);
		if (api != null) {
			message.addProperty("api", api);
		}
		handler.session.sendMessage(new TextMessage(message.toString()));
		return handler;
	}

	private void assertRefused(TestHandler handler) throws Exception {
		JsonObject expected = new JsonObject();
		expected.addProperty("type", "error");
		expected.addProperty("reason", "upgrade-required");
		expected.addProperty("apiVersion", "1.4.0");
		expected.addProperty("minApiVersion", "1.5.0");
		expected.addProperty("message", MESSAGE);
		expected.addProperty("serverVersion", "test");

		assertThat(handler.waitForType("error", 5)).isEqualTo(expected);
		CloseStatus status = handler.closed.get(5, TimeUnit.SECONDS);
		assertThat(status.getCode()).isEqualTo(4426);
		assertThat(status.getReason()).isEqualTo("upgrade required");
		// exactly one message, and no game for the code
		assertThat(handler.received).isEmpty();
		assertThat(manager.getGameIdByGameCode(gameCode)).isNull();
	}

	@Test
	void messageWithoutApiIsRefused() throws Exception {
		assertRefused(requestGame(null));
	}

	@Test
	void messageWithOlderApiIsRefused() throws Exception {
		assertRefused(requestGame("1.4.0"));
	}

	@Test
	void messageWithNumberApiIsRefused() throws Exception {
		TestHandler handler = new TestHandler();
		handler.session = wsClient.execute(handler, "ws://localhost:" + port + "/").get(5, TimeUnit.SECONDS);
		handler.session.sendMessage(new TextMessage(
				"{\"type\":\"request-game\",\"code\":\"" + gameCode + "\",\"api\":2}"));
		assertRefused(handler);
	}

	@Test
	void messageWithoutCodeIsRefusedBeforeTheCodeCheck() throws Exception {
		TestHandler handler = new TestHandler();
		handler.session = wsClient.execute(handler, "ws://localhost:" + port + "/").get(5, TimeUnit.SECONDS);
		handler.session.sendMessage(new TextMessage("{\"type\":\"ping\"}"));
		JsonObject error = handler.waitForType("error", 5);
		assertThat(error.get("reason").getAsString()).isEqualTo("upgrade-required");
		assertThat(handler.closed.get(5, TimeUnit.SECONDS).getCode()).isEqualTo(4426);
	}

	private void assertAccepted(String api) throws Exception {
		TestHandler handler = requestGame(api);
		JsonObject game = handler.waitForType("game", 5);
		assertThat(game).as(api).isNotNull();
		assertThat(game.get("apiVersion").getAsString()).isEqualTo("1.4.0");
		assertThat(manager.getGameIdByGameCode(gameCode)).isNotNull();
		assertThat(handler.closed.isDone()).isFalse();
		handler.session.close();
	}

	@Test
	void messageWithMinimumApiWorks() throws Exception {
		assertAccepted("1.5.0");
	}

	@Test
	void messageWithNewerApiWorks() throws Exception {
		assertAccepted("1.10.0");
	}

	private static HttpHeaders headers(String code, String api) {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		if (api != null) {
			headers.set("X-GHS-API", api);
		}
		return headers;
	}

	private static void assertVersionHeaders(ResponseEntity<String> response) {
		assertThat(response.getHeaders().getFirst("X-GHS-API")).isEqualTo("1.4.0");
		assertThat(response.getHeaders().getFirst("X-GHS-Min-API")).isEqualTo("1.5.0");
	}

	private void assertRefused(ResponseEntity<String> response) {
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UPGRADE_REQUIRED);
		assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
		JsonObject body = JsonParser.parseString(response.getBody()).getAsJsonObject();
		assertThat(body.get("status").getAsInt()).isEqualTo(426);
		assertThat(body.has("timestamp")).isTrue();
		assertThat(body.get("reason").getAsString()).isEqualTo("upgrade-required");
		assertThat(body.get("apiVersion").getAsString()).isEqualTo("1.4.0");
		assertThat(body.get("minApiVersion").getAsString()).isEqualTo("1.5.0");
		assertThat(body.get("message").getAsString()).isEqualTo(MESSAGE);
		assertVersionHeaders(response);
		assertThat(manager.getGameIdByGameCode(gameCode)).isNull();
	}

	@Test
	void restWithoutHeaderIsRefused() {
		assertRefused(restGet(restClient, "/game", headers(gameCode, null)));
	}

	@Test
	void restWithOlderHeaderIsRefused() {
		assertRefused(restGet(restClient, "/game", headers(gameCode, "1.4.0")));
		assertRefused(restGet(restClient, "/game", headers(gameCode, "v1.4.9")));
		assertRefused(restGet(restClient, "/game", headers(gameCode, "two")));
	}

	@Test
	void allGameEndpointsAreRefused() {
		HttpHeaders headers = headers(gameCode, "1.4.0");
		headers.setContentType(MediaType.APPLICATION_JSON);
		assertRefused(restPost(restClient, "/game", "{}", headers));
		assertRefused(restPost(restClient, "/game/initiative", "{}", headers));
		assertRefused(restPost(restClient, "/game/command", "{}", headers));
	}

	@Test
	void restWithMinimumHeaderWorks() {
		ResponseEntity<String> response = restGet(restClient, "/game", headers(gameCode, "1.5.0"));
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertVersionHeaders(response);
		assertThat(manager.getGameIdByGameCode(gameCode)).isNotNull();
	}

	@Test
	void restWithNewerHeaderWorks() {
		ResponseEntity<String> response = restGet(restClient, "/game", headers(gameCode, "1.10.0"));
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertVersionHeaders(response);
	}

	@Test
	void errorsCarryVersionHeaders() {
		// unknown game code, no game is created by POST
		HttpHeaders headers = headers(gameCode, "1.5.0");
		headers.setContentType(MediaType.APPLICATION_JSON);
		ResponseEntity<String> response = restPost(restClient, "/game", "{}", headers);
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
		assertVersionHeaders(response);
	}

	@Test
	void backupsAreNotRefused() {
		HttpHeaders headers = headers("token", null);
		headers.setContentType(MediaType.APPLICATION_JSON);
		// no backup path configured in tests
		ResponseEntity<String> response = restPost(restClient, "/backup/test.json", "{}", headers);
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_IMPLEMENTED);
		assertVersionHeaders(response);
	}

	@Test
	void webClientsCanReadTheRefusal() {
		HttpHeaders headers = headers(gameCode, null);
		headers.setOrigin("https://gloomhaven-secretariat.de");
		ResponseEntity<String> response = restGet(restClient, "/game", headers);
		assertRefused(response);
		assertThat(response.getHeaders().getAccessControlAllowOrigin()).isEqualTo("*");
		assertThat(response.getHeaders().getAccessControlExposeHeaders()).contains("X-GHS-API", "X-GHS-Min-API");
	}

	@Test
	void preflightIsNotRefused() {
		ResponseEntity<String> response = restClient.options().uri("/game")
				.header(HttpHeaders.ORIGIN, "https://gloomhaven-secretariat.de")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,x-ghs-api")
				.retrieve().toEntity(String.class);
		assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(response.getHeaders().getAccessControlAllowHeaders()).contains("x-ghs-api");
	}

}
