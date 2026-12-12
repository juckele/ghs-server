package de.champonthis.ghs.server;

import static de.champonthis.ghs.server.TestUtils.buildMinimalCharacter;
import static de.champonthis.ghs.server.TestUtils.connectAndRequestGame;
import static de.champonthis.ghs.server.TestUtils.restGet;
import static de.champonthis.ghs.server.TestUtils.restPost;
import static de.champonthis.ghs.server.TestUtils.sendGameUpdate;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.socket.TextMessage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.TestUtils.TestHandler;

/**
 * {@link ServerTests} with the merge switch on: clients without the multi-user sync fields keep working. The
 * tests of the revision rule, which the merge replaces, are overridden here with what the merge does instead.
 */
@TestPropertySource(properties = "ghs-server.merge=true")
class ServerMergeTests extends ServerTests {

	private JsonObject storedGame() {
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, gameCode);
		return JsonParser.parseString(restGet(restClient, "/game", headers).getBody()).getAsJsonObject();
	}

	/**
	 * The update with the revision the client already has is no longer dropped: it is a change like any other,
	 * merged and stored as the next revision. Play time stays the server's.
	 */
	@Override
	@Test
	void sameRevisionUpdateOnlyRefreshesPlaySeconds() throws Exception {
		TestHandler handler = connectAndRequestGame(gameCode, wsClient, wsUrl);
		JsonObject payload = handler.waitForType("game", defaultTimeout).getAsJsonObject("payload").deepCopy();
		long revision = payload.get("revision").getAsLong();
		long playSeconds = payload.get("playSeconds").getAsLong();
		int round = payload.get("round").getAsInt();

		payload.addProperty("revision", revision);
		payload.addProperty("playSeconds", playSeconds + 60);
		payload.addProperty("round", round + 5);
		sendGameUpdate(handler.session, gameCode, payload);
		Thread.sleep(300);

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 1);
		assertThat(stored.get("round").getAsInt()).isEqualTo(round + 5);
		assertThat(stored.get("playSeconds").getAsLong()).isEqualTo(playSeconds);
		handler.session.close();
	}

	/**
	 * A REST update whose revision names a base the server no longer holds is a conflict, not a bad request.
	 */
	@Override
	@Test
	void restStaleRevisionIsRejected() throws Exception {
		TestHandler wsHandler = connectAndRequestGame(gameCode, wsClient, wsUrl);
		wsHandler.waitForType("game", defaultTimeout);
		wsHandler.session.close();

		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, gameCode);
		headers.setContentType(MediaType.APPLICATION_JSON);
		JsonObject game = storedGame();
		long revision = game.get("revision").getAsLong();

		game.addProperty("revision", revision + 1);
		assertThat(restPost(restClient, "/game", game.toString(), headers).getStatusCode()).isEqualTo(HttpStatus.OK);

		// built on the revision before the game's first one, which the server never had
		game.addProperty("revision", revision);
		ResponseEntity<String> staleResp = restPost(restClient, "/game", game.toString(), headers);
		assertThat(staleResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
		assertThat(staleResp.getBody()).contains("unknown-base");
	}

	/**
	 * A stale update without changes of its own merges as nothing: no error, and the change it missed survives.
	 */
	@Override
	@Test
	void wsStaleRevisionProducesError() throws Exception {
		TestHandler handler = connectAndRequestGame(gameCode, wsClient, wsUrl);
		JsonObject payload = handler.waitForType("game", defaultTimeout).getAsJsonObject("payload").deepCopy();
		long revision = payload.get("revision").getAsLong();

		TestHandler advancer = connectAndRequestGame(gameCode, wsClient, wsUrl);
		advancer.waitForType("game", defaultTimeout);
		JsonObject advPayload = payload.deepCopy();
		advPayload.addProperty("revision", revision + 1);
		advPayload.addProperty("round", 3);
		sendGameUpdate(advancer.session, gameCode, advPayload);
		assertThat(handler.waitForType("game", defaultTimeout)).isNotNull();
		advancer.session.close();

		sendGameUpdate(handler.session, gameCode, payload);
		assertThat(handler.waitForType("error", shortTimeout)).isNull();
		assertThat(storedGame().get("round").getAsInt()).isEqualTo(3);
		handler.session.close();
	}

	/**
	 * As in {@link ServerTests}, except that sending the same change a second time collides with the first: the
	 * sender gets {@code invalid revision} and the game, the others nothing.
	 */
	@Override
	@Test
	void serverFlagIsOnlySentToFirstSession() throws Exception {
		TestHandler clientA = connectAndRequestGame(gameCode, wsClient, wsUrl);
		JsonObject gameA = clientA.waitForType("game", defaultTimeout);
		assertThat(serverFlag(gameA)).isTrue();
		TestHandler clientB = connectAndRequestGame(gameCode, wsClient, wsUrl);
		assertThat(serverFlag(clientB.waitForType("game", defaultTimeout))).isFalse();
		TestHandler clientC = connectAndRequestGame(gameCode, wsClient, wsUrl);
		assertThat(serverFlag(clientC.waitForType("game", defaultTimeout))).isFalse();

		JsonObject payload = gameA.getAsJsonObject("payload").deepCopy();
		long revision = payload.get("revision").getAsLong();
		payload.getAsJsonArray("characters").add(buildMinimalCharacter());

		// WS update
		payload.addProperty("revision", revision + 1);
		sendGameUpdate(clientC.session, gameCode, payload);
		assertThat(serverFlag(clientA.waitForType("game", defaultTimeout))).isTrue();
		assertThat(serverFlag(clientB.waitForType("game", defaultTimeout))).isFalse();

		// the same change again
		sendGameUpdate(clientC.session, gameCode, payload);
		assertThat(clientC.waitForType("error", defaultTimeout).get("message").getAsString())
				.isEqualTo("invalid revision");
		assertThat(serverFlag(clientC.waitForType("game", defaultTimeout))).isFalse();
		assertThat(clientA.waitForType("game", shortTimeout)).isNull();

		// REST update
		HttpHeaders headers = new HttpHeaders();
		headers.set(HttpHeaders.AUTHORIZATION, gameCode);
		headers.setContentType(MediaType.APPLICATION_JSON);
		JsonObject restPayload = storedGame();
		restPayload.addProperty("round", 4);
		restPayload.addProperty("revision", restPayload.get("revision").getAsLong() + 1);
		ResponseEntity<String> updateResp = restPost(restClient, "/game", restPayload.toString(), headers);
		assertThat(updateResp.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(JsonParser.parseString(updateResp.getBody()).getAsJsonObject().get("server").getAsBoolean())
				.isFalse();
		assertThat(serverFlag(clientA.waitForType("game", defaultTimeout))).isTrue();
		assertThat(serverFlag(clientB.waitForType("game", defaultTimeout))).isFalse();
		assertThat(serverFlag(clientC.waitForType("game", defaultTimeout))).isFalse();

		// REST initiative
		JsonObject initiativePayload = new JsonObject();
		initiativePayload.addProperty("playerNumber", 1);
		initiativePayload.addProperty("initiative", 25);
		ResponseEntity<String> initResp = restPost(restClient, "/game/initiative", initiativePayload.toString(),
				headers);
		assertThat(initResp.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(serverFlag(clientA.waitForType("game", defaultTimeout))).isTrue();
		assertThat(serverFlag(clientB.waitForType("game", defaultTimeout))).isFalse();
		assertThat(serverFlag(clientC.waitForType("game", defaultTimeout))).isFalse();

		clientA.session.close();
		clientB.session.close();
		clientC.session.close();
	}

	/**
	 * With the switch on, the same undo reverts the revision it names: its change is reverted on the current
	 * game, the payload isn't merged, and every client, the sender included, gets the result as a plain game.
	 */
	@Override
	@Test
	void withTheMergeSwitchOffAnUndoByRevisionIsAnUndoAsBefore() throws Exception {
		TestHandler clientA = connectAndRequestGame(gameCode, wsClient, wsUrl);
		clientA.waitForType("game", defaultTimeout);
		TestHandler clientB = connectAndRequestGame(gameCode, wsClient, wsUrl);
		JsonObject base = clientB.waitForType("game", defaultTimeout).getAsJsonObject("payload").deepCopy();
		long revision = base.get("revision").getAsLong();

		JsonObject update1 = base.deepCopy();
		update1.addProperty("revision", revision + 1);
		update1.addProperty("level", 3);
		sendGameUpdate(clientB.session, gameCode, update1);
		clientA.waitForType("game", defaultTimeout);

		JsonObject undoPayload = base.deepCopy();
		undoPayload.addProperty("revision", revision + 2);
		undoPayload.addProperty("round", 7);
		JsonObject undoMsg = new JsonObject();
		undoMsg.addProperty("type", "game-undo");
		undoMsg.addProperty("code", gameCode);
		undoMsg.addProperty("client", "b");
		undoMsg.addProperty("seq", 1);
		undoMsg.addProperty("builtOn", "rev " + (revision + 1));
		undoMsg.addProperty("revert", revision + 1);
		undoMsg.add("payload", undoPayload);
		clientB.session.sendMessage(new TextMessage(undoMsg.toString()));

		JsonArray label = new JsonArray();
		label.add("undo");
		label.add(String.valueOf(revision + 1));
		JsonObject toA = clientA.waitForType("game", defaultTimeout);
		assertThat(toA).isNotNull();
		assertThat(toA.get("undoinfo")).isEqualTo(label);
		assertThat(toA.getAsJsonObject("reverted").get(String.valueOf(revision + 1)).getAsLong())
				.isEqualTo(revision + 2);
		assertThat(toA.getAsJsonObject("payload").get("level").getAsInt()).isEqualTo(base.get("level").getAsInt());
		assertThat(toA.getAsJsonObject("payload").get("round").getAsInt()).as("the payload isn't merged")
				.isEqualTo(base.get("round").getAsInt());
		JsonObject own = clientB.waitForType("game", defaultTimeout);
		assertThat(own.get("ack").getAsLong()).isEqualTo(1);
		assertThat(own.getAsJsonObject("payload").get("revision").getAsLong()).isEqualTo(revision + 2);

		JsonObject stored = storedGame();
		assertThat(stored.get("revision").getAsLong()).isEqualTo(revision + 2);
		assertThat(stored.get("level").getAsInt()).isEqualTo(base.get("level").getAsInt());
		assertThat(stored.get("round").getAsInt()).isEqualTo(base.get("round").getAsInt());

		clientA.session.close();
		clientB.session.close();
	}

}
