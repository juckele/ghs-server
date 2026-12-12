package de.champonthis.ghs.server.socket;

import java.io.IOException;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.businesslogic.GameSync;
import de.champonthis.ghs.server.businesslogic.HandledSeqs;
import de.champonthis.ghs.server.businesslogic.Manager;
import de.champonthis.ghs.server.businesslogic.PermissionChecks;
import de.champonthis.ghs.server.entity.GameCode;
import de.champonthis.ghs.server.model.GameModel;
import de.champonthis.ghs.server.model.Identifier;
import de.champonthis.ghs.server.model.Party;
import de.champonthis.ghs.server.model.Permissions;
import de.champonthis.ghs.server.model.Settings;
import de.champonthis.ghs.server.socket.exception.SendErrorException;
import de.champonthis.ghs.server.socket.model.MessageType;
import de.champonthis.ghs.server.socket.model.RevertRequest;
import de.champonthis.ghs.server.socket.model.SyncFields;
import de.champonthis.ghs.server.socket.model.WebSocketSessionContainer;

@Component
public class MessageHandler extends TextWebSocketHandler {

	// the version of the multi-user resilience protocol the server advertises when it merges
	public static final int MUR_VERSION = 1;

	// the messages that carry a game state a client applies
	private static final Set<String> GAME_STATES = Set.of("game", "game-undo", "game-redo");

	// ordered by connection, the first session of a game is its server session
	private final List<WebSocketSessionContainer> webSocketSessions = new CopyOnWriteArrayList<>();

	private final Manager manager;
	private final HandledSeqs handledSeqs;
	private final Gson gson;

	private final String buildVersion;
	private final boolean isPublic;
	private final boolean debug;
	private final Integer ping;
	// merges updates as the multi-user resilience design describes, behind the switch ghs-server.merge
	private final GameSync gameSync;

	public MessageHandler(
			@Value("${build.version}") String buildVersion,
			@Value("${ghs-server.public:false}") boolean isPublic,
			@Value("${ghs-server.debug:false}") boolean debug,
			@Value("${ghs-server.ping:}") Integer ping,
			Manager manager,
			HandledSeqs handledSeqs,
			GameSync gameSync,
			Gson gson) {
		this.manager = manager;
		this.handledSeqs = handledSeqs;
		this.gson = gson;
		this.buildVersion = buildVersion;
		this.isPublic = isPublic;
		this.debug = debug;
		this.ping = ping;
		this.gameSync = gameSync;
	}

	@Override
	public void afterConnectionEstablished(WebSocketSession session) throws Exception {
		super.afterConnectionEstablished(session);
		webSocketSessions.add(new WebSocketSessionContainer(-1, session));
	}

	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
		super.afterConnectionClosed(session, status);
		WebSocketSessionContainer closed = findContainer(session);
		if (closed == null) {
			return;
		}
		webSocketSessions.remove(closed);
		long gameId = closed.getGameId();
		if (gameId != -1) {
			try {
				// the server session might have changed
				synchronized (manager.gameLock(gameId)) {
					if (gameSync.isEnabled()) {
						JsonObject game = gameSync.current(gameId);
						if (game != null) {
							broadcastGame(gameId, null, "game-update", game, null);
						}
					} else {
						GameModel game = manager.getGame(gameId);
						if (game != null) {
							broadcastGame(gameId, null, "game-update", game, null);
						}
					}
				}
			} catch (Exception e) {
				if (debug) {
					e.printStackTrace();
				}
			}
		}
	}

	@Override
	public void handleMessage(WebSocketSession session, WebSocketMessage<?> message) throws Exception {
		super.handleMessage(session, message);
		if (message instanceof TextMessage textMessage) {
			WebSocketSessionContainer container = findContainer(session);
			try {
				JsonObject messageObject = JsonParser.parseString(textMessage.getPayload()).getAsJsonObject();

				SyncFields fields = syncFields(session, messageObject);
				if (container != null) {
					if (fields.client() != null) {
						container.setClient(fields.client());
					}
					container.setMessageSeq(fields.seq());
				}

				if (messageObject.get("code") == null || messageObject.get("code").isJsonNull()) {
					sendError(session, "'code' missing");
				}

				String gameCode = messageObject.get("code").getAsString();

				if (!StringUtils.hasText(gameCode)) {
					sendError(session, "empty 'game code'");
				} else if (gameCode.length() > 1024) {
					sendError(session, "game code too long!");
				}

				MessageType type = messageType(session, messageObject);

				GameCode gameCodeEntity = manager.getGameCode(gameCode);
				Long gameId = gameCodeEntity != null ? gameCodeEntity.getGameId() : null;
				Permissions permissions = manager.getPermissions(gameCodeEntity);

				if (gameId == null) {
					// if first game code or public create new game for game code, only clients joining a game create it
					if (type == MessageType.REQUEST_GAME && (manager.countGameCodes() == 0 || isPublic)) {
						GameModel game = new GameModel();
						if (messageObject.get("payload") != null && !messageObject.get("payload").isJsonNull()) {
							game = gson.fromJson(messageObject.get("payload"), GameModel.class);
						}
						if (game.getRevision() != null && !Manager.validRevision(game.getRevision())) {
							sendError(session, "invalid revision");
						}
						if (gameSync.isEnabled()) {
							// kept as sent, so fields the server doesn't model survive and diffs see no difference
							// in how the server would write the game
							JsonElement payload = messageObject.get("payload");
							if (game.getRevision() == null) {
								game.setRevision(-1L);
							}
							// written once to check it as before the merge
							JsonObject written = gson.toJsonTree(game).getAsJsonObject();
							gameId = manager.createGameForCode(gameCode,
									payload != null && payload.isJsonObject() ? payload.getAsJsonObject().deepCopy()
											: written);
						} else {
							gameId = manager.createGameForCode(gameCode, game);
						}
						// the code might have been created in the meantime
						permissions = manager.getPermissionsByGameCode(gameCode);
					} else {
						sendError(session, "Invalid game code '" + gameCode + "'");
					}
				}

				synchronized (manager.gameLock(gameId)) {
					handleGameMessage(session, messageObject, fields, type, gameCode, gameId, permissions);
				}
			} catch (Exception e) {
				if (!(e instanceof SendErrorException)) {
					sendError(session, e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), false);
					if (debug) {
						e.printStackTrace();
					}
				}
			} finally {
				if (container != null) {
					container.setMessageSeq(null);
				}
			}
		}
	}

	private SyncFields syncFields(WebSocketSession session, JsonObject messageObject) throws Exception {
		try {
			return SyncFields.parse(messageObject);
		} catch (IllegalArgumentException e) {
			sendError(session, e.getMessage());
			return null;
		}
	}

	private MessageType messageType(WebSocketSession session, JsonObject messageObject) throws Exception {
		if (messageObject.get("type") == null || messageObject.get("type").isJsonNull()) {
			sendError(session, "'type' missing");
		}
		try {
			return MessageType
					.valueOf(messageObject.get("type").getAsString().toUpperCase(Locale.ROOT).replace("-", "_"));
		} catch (IllegalArgumentException e) {
			sendError(session, "invalid message type");
			return null;
		}
	}

	private void handleGameMessage(WebSocketSession session, JsonObject messageObject, SyncFields fields,
			MessageType type, String gameCode, long gameId, Permissions permissions) throws Exception {
		GameModel game = manager.getGame(gameId);

		if (game == null) {
			sendError(session, "No game found for 'id=" + gameId + "'");
		}

		if (game.getParty() == null) {
			game.setParty(new Party());
		}

		game.setServer(isServerSession(session, gameId));
		game.setServerPing(ping);

		switch (type) {
			case ERROR:
				sendError(session, "cannot send errors to server!");
				break;
			case PING:
				JsonObject pingMessage = new JsonObject();
				pingMessage.addProperty("type", "ping");
				pingMessage.addProperty("message", "pong");
				pingMessage.addProperty("serverVersion", buildVersion);
				send(session, pingMessage);
				break;
			case GAME:
			case GAME_UNDO:
			case GAME_REDO:
				if (gameSync.isEnabled()) {
					handleMergedUpdate(session, messageObject, fields, type, gameId, permissions);
					break;
				}
				if (fields.seq() != null) {
					if (handledSeqs.isHandled(gameId, fields.client(), fields.seq())) {
						// a resend after a reconnect of an update already handled, only acknowledged
						sendGame(session, game);
						break;
					}
					// handled from here on, whether it is stored, dropped or rejected
					handledSeqs.handled(gameId, fields.client(), fields.seq());
				}

				if (messageObject.get("payload") == null || messageObject.get("payload").isJsonNull()) {
					sendError(session, "'payload' missing");
				}

				GameModel gameUpdate = gson.fromJson(messageObject.get("payload"), GameModel.class);

				if (gameUpdate == null) {
					sendError(session, "invalid game payload");
				}

				if (!Manager.validRevision(gameUpdate.getRevision())) {
					sendError(session, "invalid revision");
				} else if (Objects.equals(gameUpdate.getRevision(), game.getRevision())) {
					game.setPlaySeconds(gameUpdate.getPlaySeconds());
					gameUpdate = game;
				} else if (gameUpdate.getRevision() < game.getRevision()) {
					sendError(session, "invalid revision");
				}

				if (permissions != null) {
					String permissionError = PermissionChecks.check(permissions, game, gameUpdate, gson);
					if (permissionError != null) {
						sendError(session, permissionError);
					}
				}

				gameUpdate.setServer(false);
				gameUpdate.setServerPing(ping);
				manager.setGame(gameId, gameUpdate);

				JsonObject undoInfo = new JsonObject();
				undoInfo.add("undoinfo", messageObject.get("undoinfo"));
				undoInfo.add("revision", messageObject.get("revision"));
				undoInfo.add("undolength", messageObject.get("undolength"));
				broadcastGame(gameId, session, type.toString().toLowerCase(Locale.ROOT).replace('_', '-'), gameUpdate,
						undoInfo);
				break;
			case GAME_UPDATE:
				if (messageObject.get("payload") == null || messageObject.get("payload").isJsonNull()) {
					sendError(session, "'payload' missing");
				}

				GameModel updateGame = gson.fromJson(messageObject.get("payload"), GameModel.class);

				if (updateGame == null) {
					sendError(session, "invalid game payload");
				}

				if (gameSync.isEnabled()) {
					// play time only, on the game as stored
					JsonObject playTime = gameSync.current(gameId);
					playTime.addProperty("playSeconds", updateGame.getPlaySeconds());
					playTime.addProperty("server", false);
					manager.setGameJson(gameId, playTime, null);
					broadcastGame(gameId, session, "game-update", playTime, null);
					break;
				}

				game.setPlaySeconds(updateGame.getPlaySeconds());
				game.setServer(false);
				manager.setGame(gameId, game);

				broadcastGame(gameId, session, "game-update", game, null);
				break;
			case PERMISSIONS:
				if (permissions != null) {
					sendError(session, "Cannot create permissions!");
				}

				if (messageObject.get("payload") == null || messageObject.get("payload").isJsonNull()) {
					sendError(session, "'payload' missing");
				}

				JsonElement payload = messageObject.get("payload");
				if (!payload.isJsonObject() || !payload.getAsJsonObject().has("code")
						|| !payload.getAsJsonObject().has("permissions")) {
					sendError(session, "invalid 'payload'");
				}

				String permissionGameCode = payload.getAsJsonObject().get("code").getAsString();

				if (!StringUtils.hasText(permissionGameCode)) {
					sendError(session, "empty 'game code'");
				} else if (permissionGameCode.length() > 1024) {
					sendError(session, "game code too long!");
				}

				Long permissionGameId = manager.getGameIdByGameCode(permissionGameCode);

				if (permissionGameId != null && !permissionGameId.equals(gameId)
						|| permissionGameCode.equals(gameCode)) {
					sendError(session, "'game code' already in use");
				}

				if (permissionGameId != null
						&& manager.getPermissionsByGameCode(permissionGameCode) == null) {
					sendError(session, "cannot overwrite root permissions");
				}

				Permissions permissionPermissions = gson.fromJson(
						payload.getAsJsonObject().get("permissions"),
						Permissions.class);

				if (permissionPermissions.isCharacters()) {
					permissionPermissions.setCharacter(new LinkedList<Identifier>());
				}

				if (permissionPermissions.isMonsters()) {
					permissionPermissions.setMonster(new LinkedList<Identifier>());
				}

				manager.saveGameCode(permissionGameCode, gson.toJson(permissionPermissions), gameId);
				break;
			case REQUEST_GAME:
				if (gameSync.isEnabled()) {
					sendGame(session, gameId, fields.client() != null);
				} else {
					sendGame(session, game);
				}

				JsonObject permissionsResponse = new JsonObject();
				permissionsResponse.addProperty("type", "permissions");
				permissionsResponse.add("payload", gson.toJsonTree(permissions));
				permissionsResponse.addProperty("serverVersion", buildVersion);
				send(session, permissionsResponse);

				// ask the server session for its current state (play time)
				if (!game.isServer()) {
					WebSocketSessionContainer serverContainer = serverContainer(gameId);
					if (serverContainer != null) {
						JsonObject updateResponse = new JsonObject();
						updateResponse.addProperty("type", "requestUpdate");
						updateResponse.addProperty("serverVersion", buildVersion);
						send(serverContainer, updateResponse);
					}
				}

				break;
			case REQUEST_SETTINGS:
				Settings settings = manager.getSettings(gameId);
				JsonObject settingsRequestResponse = new JsonObject();
				settingsRequestResponse.addProperty("type", "settings");

				if (settings != null) {
					settingsRequestResponse.add("payload", gson.toJsonTree(settings));
				}
				settingsRequestResponse.addProperty("serverVersion", buildVersion);
				send(session, settingsRequestResponse);
				break;
			case SETTINGS:
				// not "Permission(s) missing", clients undo their last game change on that error
				if (permissions != null && !permissions.isSettings()) {
					sendError(session, "Settings permission missing");
				}

				if (messageObject.get("payload") == null || messageObject.get("payload").isJsonNull()) {
					sendError(session, "'payload' missing");
				}

				Settings settingsUpdate = gson.fromJson(messageObject.get("payload"), Settings.class);

				if (settingsUpdate == null) {
					sendError(session, "invalid settings payload");
				}

				if (manager.getSettings(gameId) == null) {
					manager.createSettings(settingsUpdate, gameId);
				} else {
					manager.setSettings(settingsUpdate, gameId);
				}

				JsonObject settingsResponse = new JsonObject();
				settingsResponse.addProperty("type", "settings");
				settingsResponse.add("payload", gson.toJsonTree(settingsUpdate));
				broadcast(gameId, session, settingsResponse);
				break;
			default:
				sendError(session, "invalid message type");
				break;
		}
	}

	/**
	 * An update ({@code game}, {@code game-undo}, {@code game-redo}) with the merge switch on. Its base is what
	 * it names in {@code builtOn}, or for a client that names none the last game state sent to the session, or
	 * the session's last update if it sent one since. The update's change since its base is merged into the
	 * current game state and stored as the next revision, which goes to every other session as before, and back
	 * to the sender if it numbers its updates, or if others' changes were merged in. A rejected update gets a
	 * {@code rejected} message and the current game state, or for a client that doesn't number its updates
	 * {@code invalid revision} and the current game state. An undo or redo that names the revisions it reverts
	 * ({@code revert}) is handled by {@link #handleRevert}.
	 */
	private void handleMergedUpdate(WebSocketSession session, JsonObject messageObject, SyncFields fields,
			MessageType type, long gameId, Permissions permissions) throws Exception {
		WebSocketSessionContainer container = findContainer(session);
		String client = fields.client();
		Long seq = fields.seq();
		if (seq != null) {
			if (handledSeqs.isHandled(gameId, client, seq)) {
				// a resend after a reconnect of an update already handled, only acknowledged
				sendGame(session, gameId, false);
				return;
			}
			boolean known = handledSeqs.lastHandled(gameId, client) > 0;
			handledSeqs.handled(gameId, client, seq);
			// rejected until merged, so that an update that fails is a rejected base too
			gameSync.rejected(gameId, client, seq);
			if (!known && seq > 1) {
				// the server lost its record of the client, it can't tell whether this resend already landed
				GameSync.Rejection rejection = GameSync.Rejection.of(GameSync.Reason.NOT_CONFIRMED);
				logRejection(type, client, seq, gameId, rejection);
				reject(session, gameId, seq, rejection);
				return;
			}
		}

		JsonElement payload = messageObject.get("payload");
		if (payload == null || payload.isJsonNull()) {
			sendError(session, "'payload' missing");
		}

		GameModel gameUpdate = payload.isJsonObject() ? gson.fromJson(payload, GameModel.class) : null;

		if (gameUpdate == null) {
			sendError(session, "invalid game payload");
		}

		if (!Manager.validRevision(gameUpdate.getRevision())) {
			sendError(session, "invalid revision");
		}

		RevertRequest revert = type != MessageType.GAME ? revertRequest(session, messageObject) : null;
		if (revert != null) {
			if (seq == null) {
				sendError(session, "'seq' missing");
			}
			handleRevert(session, fields, type, gameId, permissions, revert, payload.getAsJsonObject(),
					gameUpdate.getRevision());
			return;
		}

		JsonObject update = payload.getAsJsonObject();
		JsonObject current = gameSync.current(gameId);
		JsonElement undoinfo = messageObject.get("undoinfo");
		GameSync.Base base;
		GameSync.Merged merged;
		try {
			GameSync.Base guess = container == null ? null
					: gameSync.guess(gameId, gameUpdate.getRevision(), container.getOwnUpdate(),
							container.getOwnUpdateRevision(), container.getGuessedBase());
			base = gameSync.base(gameId, client, fields.builtOn(), sentBase(messageObject), guess, current);
			merged = gameSync.merge(gameId, permissions, base, update, current, undoinfo);
		} catch (GameSync.RejectedException e) {
			GameSync.Rejection rejection = e.getRejection();
			logRejection(type, client, seq, gameId, rejection);
			if (seq != null) {
				reject(session, gameId, seq, rejection);
			} else if (rejection.reason() == GameSync.Reason.PERMISSION) {
				// as before the merge
				sendError(session, rejection.message());
			} else {
				// a client without merge support undoes its last step on this error, then applies the game
				sendError(session, "invalid revision", false);
				sendGame(session, gameId, false);
			}
			return;
		}

		if (seq != null) {
			gameSync.accepted(gameId, client, seq, update, merged);
		}
		if (container != null) {
			// the session's next update is assumed to be built on this one
			GameSync.Base own = new GameSync.Base(update, merged.revision());
			container.setGuessedBase(own);
			container.setOwnUpdate(own);
			container.setOwnUpdateRevision(gameUpdate.getRevision());
		}

		JsonObject undoInfo = new JsonObject();
		undoInfo.add("undoinfo", undoinfo);
		undoInfo.add("revision", messageObject.get("revision"));
		undoInfo.add("undolength", messageObject.get("undolength"));
		broadcastGame(gameId, session, type(type), merged.game(), undoInfo);

		if (seq != null) {
			// the sender gets its ack with the merged game; an undo or redo as a plain game, its own undo and redo
			// stacks already moved
			JsonObject own = new JsonObject();
			if (type == MessageType.GAME && undoinfo != null && !undoinfo.isJsonNull()) {
				own.add("undoinfo", undoinfo);
			}
			sendGameMessage(session, gameId, "game", merged.game(), own);
		} else if (merged.previousRevision() > base.revision()) {
			// a client without merge support doesn't have the changes merged in, it gets them labelled as theirs,
			// it already logged its own change
			JsonObject label = new JsonObject();
			JsonElement mergedIn = gameSync.mergedInLabel(gameId, base, merged);
			if (mergedIn != null) {
				label.add("undoinfo", mergedIn);
			}
			sendGameMessage(session, gameId, "game", merged.game(), label);
		}
	}

	/**
	 * An undo or redo by revision, with the merge switch on, from a client that numbers its updates. It names the
	 * revisions it reverts, newest first, and may carry the client's game states from before and after each, for
	 * revisions the server pruned or lost. The reverts land together as the next revision, or are rejected
	 * together. That revision goes to every other session as a plain {@code game}, so that clients without merge
	 * support don't move their undo stacks, and back to the sender. It is labelled ({@code undoinfo})
	 * {@code ["undo", "42"]} or {@code ["redo", "43"]}, and {@code reverted} maps each revision named to the
	 * revision that reverts it. If every revision named was already reverted, nothing is stored and only the
	 * sender gets the current game, with {@code reverted} naming the earlier reverts. The payload is the client's
	 * own game state after its undo; it isn't merged, it is the base of the client's later updates built on this
	 * one.
	 */
	private void handleRevert(WebSocketSession session, SyncFields fields, MessageType type, long gameId,
			Permissions permissions, RevertRequest revert, JsonObject update, long updateRevision) throws Exception {
		String client = fields.client();
		long seq = fields.seq();
		JsonObject current = gameSync.current(gameId);
		GameSync.Reverted reverted;
		try {
			gameSync.checkBuiltOn(gameId, client, fields.builtOn());
			reverted = gameSync.revert(gameId, permissions, type == MessageType.GAME_REDO, revert.revisions(),
					revert.snapshots(), current);
		} catch (GameSync.RejectedException e) {
			logRejection(type, client, seq, gameId, e.getRejection());
			reject(session, gameId, seq, e.getRejection());
			return;
		}

		JsonObject game = reverted.merged() != null ? reverted.merged().game() : current;
		gameSync.accepted(gameId, client, seq, update, revision(game));
		WebSocketSessionContainer container = findContainer(session);
		if (container != null) {
			GameSync.Base own = new GameSync.Base(update, revision(game));
			container.setGuessedBase(own);
			container.setOwnUpdate(own);
			container.setOwnUpdateRevision(updateRevision);
		}

		JsonObject additional = new JsonObject();
		if (reverted.label() != null) {
			additional.add("undoinfo", reverted.label());
		}
		JsonObject revertedBy = new JsonObject();
		reverted.revertedBy().forEach((revision, by) -> revertedBy.addProperty(String.valueOf(revision), by));
		additional.add("reverted", revertedBy);
		if (reverted.merged() != null) {
			broadcastGame(gameId, session, type(MessageType.GAME), game, additional.deepCopy());
		}
		sendGameMessage(session, gameId, type(MessageType.GAME), game, additional);
	}

	private RevertRequest revertRequest(WebSocketSession session, JsonObject messageObject) throws Exception {
		try {
			return RevertRequest.parse(messageObject);
		} catch (IllegalArgumentException e) {
			sendError(session, e.getMessage());
			return null;
		}
	}

	private void logRejection(MessageType type, String client, Long seq, long gameId,
			GameSync.Rejection rejection) {
		if (debug) {
			System.err.println("rejected " + type(type) + (seq != null ? " seq " + seq + " of " + client : "")
					+ " in game " + gameId + ": " + rejection.reason().wireName() + " " + rejection.groups()
					+ (rejection.message() != null ? " " + rejection.message() : ""));
		}
	}

	// the game state a client sent as the base of its update, for one the server pruned or lost
	private static JsonObject sentBase(JsonObject messageObject) {
		JsonElement base = messageObject.get("base");
		return base != null && base.isJsonObject() ? base.getAsJsonObject() : null;
	}

	/**
	 * Tells the sender its update was rejected and sends it the current game state. Both acknowledge the update.
	 */
	private void reject(WebSocketSession session, long gameId, long seq, GameSync.Rejection rejection)
			throws IOException {
		JsonObject rejected = new JsonObject();
		rejected.addProperty("type", "rejected");
		rejected.addProperty("seq", seq);
		rejected.addProperty("reason", rejection.reason().wireName());
		if (!rejection.groups().isEmpty()) {
			JsonArray groups = new JsonArray();
			rejection.groups().forEach(groups::add);
			rejected.add("groups", groups);
		}
		if (rejection.message() != null) {
			rejected.addProperty("message", rejection.message());
		}
		rejected.addProperty("serverVersion", buildVersion);
		send(session, rejected);
		sendGame(session, gameId, false);
	}

	// the game as it is, to the session only
	private void sendGame(WebSocketSession session, GameModel game) throws IOException {
		JsonObject gameResponse = new JsonObject();
		gameResponse.addProperty("type", "game");
		gameResponse.add("payload", gson.toJsonTree(game));
		gameResponse.addProperty("serverVersion", buildVersion);
		send(session, gameResponse);
	}

	/**
	 * With the merge switch on, the game as stored, to the session only. {@code advertise} tells a client that
	 * sent its id that the server merges: {@code "mur": 1} beside {@code type}, on the reply to
	 * {@code request-game}.
	 */
	private void sendGame(WebSocketSession session, long gameId, boolean advertise) throws IOException {
		JsonObject additional = new JsonObject();
		if (advertise) {
			additional.addProperty("mur", MUR_VERSION);
		}
		sendGameMessage(session, gameId, type(MessageType.GAME), gameSync.current(gameId), additional);
	}

	// a game state to the session only, with its server flag; the base guessed for the session's next update
	private void sendGameMessage(WebSocketSession session, long gameId, String type, JsonObject game,
			JsonObject additional) throws IOException {
		WebSocketSessionContainer container = findContainer(session);
		JsonObject payload = game.deepCopy();
		payload.addProperty("server", container != null && container == serverContainer(gameId));
		setPing(payload);
		JsonObject response = new JsonObject();
		response.addProperty("type", type);
		if (additional != null) {
			additional.entrySet().forEach(entry -> response.add(entry.getKey(), entry.getValue()));
		}
		response.add("payload", payload);
		response.addProperty("serverVersion", buildVersion);
		if (container != null) {
			container.setGuessedBase(new GameSync.Base(payload, revision(payload)));
		}
		send(session, response);
	}

	/**
	 * Sends the game to all sessions of the game except {@code exclude}, each with
	 * its own server flag and ack.
	 */
	public void broadcastGame(long gameId, WebSocketSession exclude, String type, GameModel game,
			JsonObject additional) {
		game.setServer(false);
		game.setServerPing(ping);
		broadcastGame(gameId, exclude, type, gson.toJsonTree(game).getAsJsonObject(), additional);
	}

	/**
	 * Sends the game, a JSON tree that isn't changed, to all sessions of the game except {@code exclude}, each
	 * with its own server flag and ack. With the merge switch on, a game state ({@code game}, {@code game-undo},
	 * {@code game-redo}) becomes the base guessed for each session's next update.
	 */
	public void broadcastGame(long gameId, WebSocketSession exclude, String type, JsonObject game,
			JsonObject additional) {
		WebSocketSessionContainer serverContainer = serverContainer(gameId);
		// copied once, only the server flag differs per session
		JsonObject payload = game.deepCopy();
		payload.addProperty("server", false);
		setPing(payload);
		GameSync.Base sent = gameSync.isEnabled() && GAME_STATES.contains(type)
				? new GameSync.Base(payload.deepCopy(), revision(payload))
				: null;
		JsonObject response = new JsonObject();
		response.addProperty("type", type);
		response.add("payload", payload);
		if (additional != null) {
			additional.entrySet().forEach(entry -> response.add(entry.getKey(), entry.getValue()));
		}
		response.addProperty("serverVersion", buildVersion);
		for (WebSocketSessionContainer container : webSocketSessions) {
			if (container.getGameId() != gameId || container.isSession(exclude)) {
				continue;
			}
			payload.addProperty("server", container == serverContainer);
			if (sent != null) {
				container.setGuessedBase(sent);
			}
			send(container, response);
		}
	}

	private void setPing(JsonObject payload) {
		if (ping != null) {
			payload.addProperty("serverPing", ping);
		} else {
			payload.remove("serverPing");
		}
	}

	private static long revision(JsonObject game) {
		JsonElement revision = game.get("revision");
		return revision != null && revision.isJsonPrimitive() && revision.getAsJsonPrimitive().isNumber()
				? revision.getAsLong()
				: 0;
	}

	private static String type(MessageType type) {
		return type.toString().toLowerCase(Locale.ROOT).replace('_', '-');
	}

	/**
	 * Sends the message to all sessions of the game except {@code exclude}, each with its own ack.
	 */
	public void broadcast(long gameId, WebSocketSession exclude, JsonObject message) {
		message.addProperty("serverVersion", buildVersion);
		for (WebSocketSessionContainer container : webSocketSessions) {
			if (container.getGameId() == gameId && !container.isSession(exclude)) {
				send(container, message);
			}
		}
	}

	private void send(WebSocketSessionContainer container, JsonObject message) {
		try {
			addAck(container, message, null);
			container.send(new TextMessage(gson.toJson(message)));
		} catch (IOException | IllegalStateException e) {
			// closed session, the others must still receive the message
			if (debug) {
				e.printStackTrace();
			}
		}
	}

	private void send(WebSocketSession session, JsonObject message) throws IOException {
		send(session, message, null);
	}

	private void send(WebSocketSession session, JsonObject message, Long messageSeq) throws IOException {
		WebSocketSessionContainer container = findContainer(session);
		addAck(container, message, messageSeq);
		TextMessage textMessage = new TextMessage(gson.toJson(message));
		if (container != null) {
			container.send(textMessage);
		} else {
			session.sendMessage(textMessage);
		}
	}

	/**
	 * Every message to a session that named its client carries an {@code ack}: the highest seq from that client
	 * the server has handled, 0 if none. Messages from other clients stay as they are. {@code messageSeq} is the
	 * seq of a message rejected before it was recorded as handled.
	 */
	private void addAck(WebSocketSessionContainer container, JsonObject message, Long messageSeq) {
		String client = container != null ? container.getClient() : null;
		if (client == null) {
			message.remove("ack");
			return;
		}
		long ack = handledSeqs.lastHandled(container.getGameId(), client);
		if (messageSeq != null) {
			ack = Math.max(ack, messageSeq);
		}
		message.addProperty("ack", ack);
	}

	private WebSocketSessionContainer findContainer(WebSocketSession session) {
		for (WebSocketSessionContainer container : webSocketSessions) {
			if (container.isSession(session)) {
				return container;
			}
		}
		return null;
	}

	// the first session of a game is its server session
	private WebSocketSessionContainer serverContainer(long gameId) {
		for (WebSocketSessionContainer container : webSocketSessions) {
			if (container.getGameId() == gameId) {
				return container;
			}
		}
		return null;
	}

	/**
	 * Assigns the session to the game and returns whether it is the first
	 * (server) session of the game.
	 */
	public boolean isServerSession(WebSocketSession session, long gameId) {
		boolean earlierSession = false;
		for (WebSocketSessionContainer container : webSocketSessions) {
			if (container.isSession(session)) {
				container.setGameId(gameId);
				return !earlierSession;
			} else if (container.getGameId() == gameId) {
				earlierSession = true;
			}
		}
		return false;
	}

	protected void sendError(WebSocketSession session, String message) throws Exception {
		sendError(session, message, true);
	}

	protected void sendError(WebSocketSession session, String message, boolean stop) throws Exception {
		JsonObject error = new JsonObject();
		error.addProperty("type", "error");
		error.addProperty("message", message);
		error.addProperty("serverVersion", buildVersion);
		// an error answers the message being handled, so it acknowledges its seq
		WebSocketSessionContainer container = findContainer(session);
		send(session, error, container != null ? container.getMessageSeq() : null);
		if (stop) {
			throw new SendErrorException("Error: " + message);
		}
	}

}
