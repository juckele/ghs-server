package de.champonthis.ghs.server.businesslogic;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.entity.Game;
import de.champonthis.ghs.server.entity.GameCode;
import de.champonthis.ghs.server.entity.Setting;
import de.champonthis.ghs.server.model.GameModel;
import de.champonthis.ghs.server.model.Permissions;
import de.champonthis.ghs.server.model.Settings;
import de.champonthis.ghs.server.repository.GameCodeRepository;
import de.champonthis.ghs.server.repository.GameRepository;
import de.champonthis.ghs.server.repository.SettingRepository;

@Component
public class Manager implements SmartInitializingSingleton {

	private final Gson gson;
	private final GameRepository gameRepository;
	private final GameCodeRepository gameCodeRepository;
	private final SettingRepository settingRepository;
	private final RevisionHistory revisionHistory;
	private final boolean gameCodesDump;
	private final ConcurrentHashMap<Long, Object> gameLocks = new ConcurrentHashMap<>();

	// far below 2^53, clients store revisions as javascript numbers and must still be able to increment them
	public static final long MAX_REVISION = 1L << 50;

	public Manager(
			@Value("${ghs-server.gameCodesDump:true}") boolean gameCodesDump,
			Gson gson,
			GameRepository gameRepository,
			GameCodeRepository gameCodeRepository,
			SettingRepository settingRepository,
			RevisionHistory revisionHistory) {
		this.gson = gson;
		this.gameRepository = gameRepository;
		this.gameCodeRepository = gameCodeRepository;
		this.settingRepository = settingRepository;
		this.revisionHistory = revisionHistory;
		this.gameCodesDump = gameCodesDump;
	}

	@Override
	public void afterSingletonsInstantiated() {
		if (gameCodesDump) {
			List<GameCode> gameCodes = gameCodes();
			if (gameCodes != null) {
				for (GameCode gameCode : gameCodes) {
					String code = gameCode.getGameCode();
					String jsonPath = gameCode.getJsonPath();
					if (jsonPath == null) {
						jsonPath = "[ALL]";
					}
					Long gameId = gameCode.getGameId();

					boolean game = gameRepository.existsById(gameId);
					boolean settings = settingRepository.existsById(gameId);

					if (!game) {
						System.err.println("NO GAME for GAMECODE '" + code + "' found!");
					} else {
						System.out.println(
								"\nGAMECODE '" + code + "' GRANTING '" + jsonPath + "' ON GAME '" + gameId
										+ (settings ? "' WITH SETTINGS" : "'") + "\n");
					}
				}
			}
		}
	}

	public List<GameCode> gameCodes() {
		try {
			return gameCodeRepository.findAll();
		} catch (Exception e) {
			System.err.println(e.getMessage());
		}
		return null;
	}

	public long countGameCodes() {
		return gameCodeRepository.count();
	}

	public static boolean validRevision(Long revision) {
		return revision != null && revision <= MAX_REVISION;
	}

	// guards read-check-write of a game, concurrent updates with the same revision must not both be accepted
	public Object gameLock(long gameId) {
		return gameLocks.computeIfAbsent(gameId, id -> new Object());
	}

	// creates the game only once, even if several clients connect with a new code at the same time
	public synchronized Long createGameForCode(String code, GameModel gameModel) {
		Long gameId = getGameIdByGameCode(code);
		if (gameId != null) {
			return gameId;
		}
		if (gameModel.getRevision() == null) {
			gameModel.setRevision(-1L);
		}
		gameId = createGame(gameModel);
		createGameCode(code, gameId);
		return gameId;
	}

	public void createGameCode(String code, long gameId) {
		GameCode gameCode = new GameCode();
		gameCode.setGameCode(code);
		gameCode.setGameId(gameId);
		gameCodeRepository.save(gameCode);
	}

	public void saveGameCode(String code, String permissions, long gameId) {
		GameCode gameCode = new GameCode();
		gameCode.setGameCode(code);
		gameCode.setJsonPath(permissions);
		gameCode.setGameId(gameId);
		gameCodeRepository.save(gameCode);
	}

	public GameCode getGameCode(String code) {
		return gameCodeRepository.findById(code).orElse(null);
	}

	public Long getGameIdByGameCode(String code) {
		GameCode gameCode = getGameCode(code);
		return gameCode != null ? gameCode.getGameId() : null;
	}

	public Permissions getPermissionsByGameCode(String code) {
		return getPermissions(getGameCode(code));
	}

	// null for the root game code without restrictions
	public Permissions getPermissions(GameCode gameCode) {
		if (gameCode != null && StringUtils.hasText(gameCode.getJsonPath())) {
			return gson.fromJson(gameCode.getJsonPath(), Permissions.class);
		}
		return null;
	}

	public GameModel getGame(long id) {
		Game game = gameRepository.findById(id).orElse(null);

		if (game != null && StringUtils.hasText(game.getGame())) {
			return gson.fromJson(game.getGame(), GameModel.class);
		}

		return null;
	}

	/**
	 * Creates the game for the code from a game state as JSON, kept as it is, so fields the server doesn't model
	 * survive. As {@link #createGameForCode(String, GameModel)}, only once.
	 */
	public synchronized Long createGameForCode(String code, JsonObject game) {
		Long gameId = getGameIdByGameCode(code);
		if (gameId != null) {
			return gameId;
		}
		JsonElement revision = game.get("revision");
		if (revision == null || revision.isJsonNull()) {
			game.addProperty("revision", -1L);
		}
		Game entity = new Game();
		entity.setGame(game.toString());
		entity = gameRepository.save(entity);
		storeRevision(entity.getId(), game.get("revision").getAsLong(), entity.getGame(), null);
		createGameCode(code, entity.getId());
		return entity.getId();
	}

	/**
	 * The stored game as a JSON tree, with fields the server doesn't model, a new tree on each call.
	 */
	public JsonObject getGameJson(long id) {
		Game game = gameRepository.findById(id).orElse(null);

		if (game != null && StringUtils.hasText(game.getGame())) {
			return JsonParser.parseString(game.getGame()).getAsJsonObject();
		}

		return null;
	}

	/**
	 * Stores the game as it is, with the label ({@code undoinfo}) of the update that made it for the revision
	 * history, {@code null} for none.
	 */
	public void setGameJson(long id, JsonObject gameJson, JsonElement label) {
		Game game = gameRepository.findById(id).orElse(null);

		if (game != null) {
			game.setGame(gameJson.toString());
			gameRepository.save(game);
			JsonElement revision = gameJson.get("revision");
			storeRevision(id, revision != null && !revision.isJsonNull() ? revision.getAsLong() : null,
					game.getGame(), label);
		}
	}

	public Long createGame(GameModel gameModel) {
		Game game = new Game();
		game.setGame(gson.toJson(gameModel));
		game = gameRepository.save(game);
		storeRevision(game.getId(), gameModel.getRevision(), game.getGame());
		return game.getId();
	}

	public void setGame(long id, GameModel gameModel) {
		Game game = gameRepository.findById(id).orElse(null);

		if (game != null) {
			game.setGame(gson.toJson(gameModel));
			gameRepository.save(game);
			storeRevision(id, gameModel.getRevision(), game.getGame());
		}
	}

	// every stored game goes into the revision history, for the merge to look up bases
	private void storeRevision(long gameId, Long revision, String game) {
		storeRevision(gameId, revision, game, null);
	}

	private void storeRevision(long gameId, Long revision, String game, JsonElement label) {
		if (revision != null) {
			revisionHistory.store(gameId, revision, game, label);
		}
	}

	public Settings getSettings(long gameId) {
		Setting setting = settingRepository.findById(gameId).orElse(null);

		if (setting != null && StringUtils.hasText(setting.getSettings())) {
			return gson.fromJson(setting.getSettings(), Settings.class);
		}

		return null;
	}

	public void createSettings(Settings settings, long gameId) {
		Setting setting = new Setting();
		setting.setSettings(gson.toJson(settings));
		setting.setGameId(gameId);
		settingRepository.save(setting);
	}

	public void setSettings(Settings settings, long gameId) {
		Setting setting = settingRepository.findById(gameId).orElse(null);

		if (settings != null && setting != null) {
			setting.setSettings(gson.toJson(settings));
			settingRepository.save(setting);
		}
	}

}
