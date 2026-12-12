package de.champonthis.ghs.server.socket;

import java.io.IOException;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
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
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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
import de.champonthis.ghs.server.socket.model.SyncFields;
import de.champonthis.ghs.server.socket.model.WebSocketSessionContainer;

@Component
public class MessageHandler extends TextWebSocketHandler {

	// the version of the multi-user resilience protocol the server advertises when it merges
	public static final int MUR_VERSION = 1;

	// ordered by connection, the first session of a game is its server session
	private final List<WebSocketSessionContainer> webSocketSessions = new CopyOnWriteArrayList<>();

	private final Manager manager;
	private final HandledSeqs handledSeqs;
	private final Gson gson;

	private final String buildVersion;
	private final boolean isPublic;
	private final boolean debug;
	private final Integer ping;
	// merge updates as the multi-user resilience design describes, off by default
	private final boolean merge;

	public MessageHandler(
			@Value("${build.version}") String buildVersion,
			@Value("${ghs-server.public:false}") boolean isPublic,
			@Value("${ghs-server.debug:false}") boolean debug,
			@Value("${ghs-server.ping:}") Integer ping,
			@Value("${ghs-server.merge:false}") boolean merge,
			Manager manager,
			HandledSeqs handledSeqs,
			Gson gson) {
		this.manager = manager;
		this.handledSeqs = handledSeqs;
		this.gson = gson;
		this.buildVersion = buildVersion;
		this.isPublic = isPublic;
		this.debug = debug;
		this.ping = ping;
		this.merge = merge;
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
					GameModel game = manager.getGame(gameId);
					if (game != null) {
						broadcastGame(gameId, null, "game-update", game, null);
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
						gameId = manager.createGameForCode(gameCode, game);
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
				sendGame(session, game, merge && fields.client() != null);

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

	// the game as it is, to the session only
	private void sendGame(WebSocketSession session, GameModel game) throws IOException {
		sendGame(session, game, false);
	}

	/**
	 * The game as it is, to the session only. {@code advertise} tells a client that sent its id that the server
	 * merges: {@code "mur": 1} beside {@code type}, on the reply to {@code request-game}.
	 */
	private void sendGame(WebSocketSession session, GameModel game, boolean advertise) throws IOException {
		JsonObject gameResponse = new JsonObject();
		gameResponse.addProperty("type", "game");
		if (advertise) {
			gameResponse.addProperty("mur", MUR_VERSION);
		}
		gameResponse.add("payload", gson.toJsonTree(game));
		gameResponse.addProperty("serverVersion", buildVersion);
		send(session, gameResponse);
	}

	/**
	 * Sends the game to all sessions of the game except {@code exclude}, each with
	 * its own server flag and ack.
	 */
	public void broadcastGame(long gameId, WebSocketSession exclude, String type, GameModel game,
			JsonObject additional) {
		WebSocketSessionContainer serverContainer = serverContainer(gameId);
		game.setServer(false);
		game.setServerPing(ping);
		// serialized once, only the server flag differs per session
		JsonObject payload = gson.toJsonTree(game).getAsJsonObject();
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
			send(container, response);
		}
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
