package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restPost;
import static de.champonthis.ghs.server.TestUtils.sendGameUpdate;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

import com.google.gson.JsonObject;

import de.champonthis.ghs.server.TestUtils.TestHandler;
import de.champonthis.ghs.server.businesslogic.Manager;
import de.champonthis.ghs.server.businesslogic.RevisionHistory;

/**
 * Every revision the server stores goes into the revision history, over the websocket and over REST.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RevisionHistoryServerTests {

	@LocalServerPort
	private int port;

	@Autowired
	private Manager manager;

	@Autowired
	private RevisionHistory revisionHistory;

	private final int timeout = 5;

	@Test
	void storedRevisionsAreInTheHistory() throws Exception {
		String code = "history-" + UUID.randomUUID();
		TestHandler a = connectAndRequestGame(code, new StandardWebSocketClient(), "ws://localhost:" + port + "/");
		JsonObject base = a.waitForType("game", timeout).getAsJsonObject("payload");
		long revision = base.get("revision").getAsLong();
		long gameId = manager.getGameIdByGameCode(code);
		assertThat(revisionHistory.revisions(gameId)).as("the new game").containsExactly(revision);

		JsonObject update = base.deepCopy();
		update.addProperty("revision", revision + 1);
		update.addProperty("round", 2);
		sendGameUpdate(a.session, code, update);
		long deadline = System.currentTimeMillis() + timeout * 1000;
		while (revisionHistory.gameAt(gameId, revision + 1).isEmpty() && System.currentTimeMillis() < deadline) {
			Thread.sleep(20);
		}
		assertThat(revisionHistory.gameAt(gameId, revision + 1)).isPresent()
				.hasValueSatisfying(game -> assertThat(game.get("round").getAsInt()).isEqualTo(2));

		RestClient restClient = RestClient.builder().baseUrl("http://localhost:" + port)
				.defaultStatusHandler(status -> true, (request, response) -> {
				}).build();
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, code);
		headers.setContentType(MediaType.APPLICATION_JSON);
		JsonObject restUpdate = base.deepCopy();
		restUpdate.addProperty("revision", revision + 2);
		restUpdate.addProperty("round", 3);
		assertThat(restPost(restClient, "/game", restUpdate.toString(), headers).getStatusCode())
				.isEqualTo(HttpStatus.OK);

		assertThat(revisionHistory.revisions(gameId)).containsExactly(revision, revision + 1, revision + 2);
		assertThat(revisionHistory.gameAt(gameId, revision + 2).orElseThrow().get("round").getAsInt()).isEqualTo(3);
		assertThat(revisionHistory.gameAt(gameId, revision).orElseThrow().get("round").getAsInt())
				.isEqualTo(base.get("round").getAsInt());

		a.session.close();
	}

}
