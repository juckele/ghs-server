package de.champonthis.ghs.server.businesslogic;

import java.util.List;
import java.util.Objects;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import de.champonthis.ghs.server.model.GameCharacterModel;
import de.champonthis.ghs.server.model.GameModel;
import de.champonthis.ghs.server.model.GameMonsterModel;
import de.champonthis.ghs.server.model.Identifier;
import de.champonthis.ghs.server.model.Party;
import de.champonthis.ghs.server.model.Permissions;

public final class PermissionChecks {

	private PermissionChecks() {
	}

	// display state of a character that restricted codes don't sync for characters they may not change
	private static final List<String> CHARACTER_DISPLAY_STATE = List.of("attackModifierDeckVisible",
			"lootCardsVisible", "itemsVisible");

	/**
	 * Checks a client's change, from the game state it was built on to its update, for a restricted game code,
	 * returns the error message or null. Both are JSON trees as the merge takes them. As
	 * {@link #check(Permissions, GameModel, GameModel, Gson)} does for the update's models, the update's display
	 * state of characters the code may not change is set back to the base's, so the change leaves it alone.
	 */
	public static String checkChange(Permissions permissions, JsonObject base, JsonObject update, Gson gson) {
		GameModel baseModel = gson.fromJson(base, GameModel.class);
		GameModel updateModel = gson.fromJson(update, GameModel.class);
		// as for the stored game, a game without a party has an empty one
		if (baseModel.getParty() == null) {
			baseModel.setParty(new Party());
		}
		if (updateModel.getParty() == null) {
			updateModel.setParty(new Party());
		}
		String error = check(permissions, baseModel, updateModel, gson);
		if (error == null && !permissions.isCharacters()) {
			keepDisplayState(permissions, base, update);
		}
		return error;
	}

	private static void keepDisplayState(Permissions permissions, JsonObject base, JsonObject update) {
		JsonArray baseCharacters = array(base.get("characters"));
		JsonArray updateCharacters = array(update.get("characters"));
		if (baseCharacters == null || updateCharacters == null) {
			return;
		}
		for (JsonElement updateElement : updateCharacters) {
			if (!updateElement.isJsonObject()) {
				continue;
			}
			JsonObject updateCharacter = updateElement.getAsJsonObject();
			String name = string(updateCharacter.get("name"));
			String edition = string(updateCharacter.get("edition"));
			if (permitted(permissions.getCharacter(), name, edition)) {
				continue;
			}
			for (JsonElement baseElement : baseCharacters) {
				if (!baseElement.isJsonObject()) {
					continue;
				}
				JsonObject baseCharacter = baseElement.getAsJsonObject();
				if (!same(name, edition, string(baseCharacter.get("name")), string(baseCharacter.get("edition")))) {
					continue;
				}
				for (String field : CHARACTER_DISPLAY_STATE) {
					copyField(baseCharacter, updateCharacter, field);
				}
				JsonElement baseDeck = baseCharacter.get("attackModifierDeck");
				JsonElement updateDeck = updateCharacter.get("attackModifierDeck");
				if (baseDeck != null && baseDeck.isJsonObject() && updateDeck != null && updateDeck.isJsonObject()) {
					copyField(baseDeck.getAsJsonObject(), updateDeck.getAsJsonObject(), "active");
				}
				break;
			}
		}
	}

	private static void copyField(JsonObject from, JsonObject to, String field) {
		JsonElement value = from.get(field);
		if (value == null) {
			to.remove(field);
		} else {
			to.add(field, value.deepCopy());
		}
	}

	private static JsonArray array(JsonElement element) {
		return element != null && element.isJsonArray() ? element.getAsJsonArray() : null;
	}

	private static String string(JsonElement element) {
		return element != null && element.isJsonPrimitive() ? element.getAsString() : null;
	}

	/**
	 * Checks the update of a restricted game code against the stored game,
	 * returns the error message or null. Figures of the stored game the code may
	 * not change get the allowed values of the update.
	 */
	public static String check(Permissions permissions, GameModel game, GameModel gameUpdate, Gson gson) {
		// serialized once, the figure checks need them per figure
		boolean scenarioChanged = changed(gson, gameUpdate.getScenario(), game.getScenario());
		boolean lootDeckChanged = changed(gson, gameUpdate.getLootDeck(), game.getLootDeck());
		boolean partyChanged = changed(gson, gameUpdate.getParty(), game.getParty());
		boolean stateChanged = gameUpdate.getState() != game.getState();

		if (!permissions.isScenario() && (scenarioChanged
				|| changed(gson, gameUpdate.getSections(), game.getSections())
				|| !Objects.equals(gameUpdate.getEdition(), game.getEdition()))) {
			return "Permission(s) missing: scenario";
		}
		if (!permissions.isElements() && changed(gson, gameUpdate.getElementBoard(), game.getElementBoard())) {
			return "Permission(s) missing: elements";
		}
		if (!permissions.isLootDeck() && lootDeckChanged) {
			return "Permission(s) missing: lootDeck";
		}
		if (!permissions.isRound() && (gameUpdate.getRound() != game.getRound() || stateChanged)) {
			return "Permission(s) missing: round";
		}
		if (!permissions.isLevel() && gameUpdate.getLevel() != game.getLevel()) {
			return "Permission(s) missing: level";
		}
		if (!permissions.isAttackModifiers()
				&& (changed(gson, gameUpdate.getMonsterAttackModifierDeck(), game.getMonsterAttackModifierDeck())
						|| changed(gson, gameUpdate.getAllyAttackModifierDeck(), game.getAllyAttackModifierDeck()))) {
			return "Permission(s) missing: attackModifiers";
		}
		if (!permissions.isParty() && (partyChanged || changed(gson, gameUpdate.getParties(), game.getParties()))) {
			return "Permission(s) missing: party";
		}

		boolean roundPermissions = permissions.isRound() && stateChanged;
		boolean lootDeckPermissions = permissions.isLootDeck() && lootDeckChanged;
		boolean scenarioPermissions = permissions.isScenario() && scenarioChanged;

		if (!permissions.isCharacters()) {
			for (GameCharacterModel updateCharacter : gameUpdate.getCharacters()) {
				boolean characterPermission = false;
				for (GameCharacterModel character : game.getCharacters()) {
					if (!same(updateCharacter.getName(), updateCharacter.getEdition(), character.getName(),
							character.getEdition())) {
						continue;
					}
					if (permitted(permissions.getCharacter(), character.getName(), character.getEdition())) {
						characterPermission = true;
						break;
					}

					// display state of other characters is not synced from restricted codes
					updateCharacter.getAttackModifierDeck().setActive(character.getAttackModifierDeck().isActive());
					updateCharacter.setAttackModifierDeckVisible(character.isAttackModifierDeckVisible());
					updateCharacter.setLootCardsVisible(character.isLootCardsVisible());
					updateCharacter.setItemsVisible(character.isItemsVisible());

					if (permissions.isRound()) {
						character.setOff(updateCharacter.isOff());
						character.setActive(updateCharacter.isActive());
						character.setEntityConditions(updateCharacter.getEntityConditions());
					}

					if (roundPermissions || scenarioPermissions) {
						character.setOff(updateCharacter.isOff());
						character.setActive(updateCharacter.isActive());
						character.setInitiative(updateCharacter.getInitiative());
						character.setEntityConditions(updateCharacter.getEntityConditions());
						character.setAttackModifierDeck(updateCharacter.getAttackModifierDeck());
					}

					if (scenarioPermissions) {
						character.setHealth(updateCharacter.getHealth());
						character.setMaxHealth(updateCharacter.getMaxHealth());
						character.setLoot(updateCharacter.getLoot());
						character.setLootCards(updateCharacter.getLootCards());
						character.setTreasures(updateCharacter.getTreasures());
						character.setExperience(updateCharacter.getExperience());
						character.setEntityConditions(updateCharacter.getEntityConditions());
						character.setSummons(updateCharacter.getSummons());
						character.setExhausted(updateCharacter.isExhausted());
						character.setToken(updateCharacter.getToken());
					}

					if (lootDeckPermissions) {
						character.setLoot(updateCharacter.getLoot());
						character.setLootCards(updateCharacter.getLootCards());
					}

					if (!changed(gson, updateCharacter, character)) {
						characterPermission = true;
						break;
					}
				}
				if (!characterPermission) {
					return "Permission(s) missing: characters";
				}
			}
		}

		if (!permissions.isMonsters()) {
			for (GameMonsterModel updateMonster : gameUpdate.getMonsters()) {
				boolean monsterPermission = false;
				for (GameMonsterModel monster : game.getMonsters()) {
					if (!same(updateMonster.getName(), updateMonster.getEdition(), monster.getName(),
							monster.getEdition())) {
						continue;
					}
					if (permitted(permissions.getMonster(), monster.getName(), monster.getEdition())) {
						monsterPermission = true;
						break;
					}

					if (permissions.isRound()) {
						monster.setOff(updateMonster.isOff());
						monster.setActive(updateMonster.isActive());
						monster.setEntities(updateMonster.getEntities());
					}

					if (roundPermissions) {
						monster.setAbility(updateMonster.getAbility());
						monster.setAbilities(updateMonster.getAbilities());
						monster.setEntities(updateMonster.getEntities());
						monster.setActive(updateMonster.isActive());
						monster.setOff(updateMonster.isOff());
					}

					if (scenarioPermissions || !changed(gson, updateMonster, monster)) {
						monsterPermission = true;
						break;
					}
				}
				if (!monsterPermission && !game.getMonsters().isEmpty() && !scenarioPermissions) {
					return "Permission(s) missing: monsters";
				}
			}
		}

		return removedFigures(permissions, game, gameUpdate, scenarioChanged, partyChanged);
	}

	// compares the json trees, the order of map keys is irrelevant
	private static boolean changed(Gson gson, Object update, Object current) {
		return !gson.toJsonTree(update).equals(gson.toJsonTree(current));
	}

	/**
	 * The figure checks only look at figures of the update, so figures removed by
	 * the update are checked here. Returns the error message or null.
	 */
	private static String removedFigures(Permissions permissions, GameModel game, GameModel gameUpdate,
			boolean scenarioChanged, boolean partyChanged) {
		if (!permissions.isCharacters() && !(permissions.isParty() && partyChanged)) {
			for (GameCharacterModel character : game.getCharacters()) {
				boolean kept = gameUpdate.getCharacters().stream()
						.anyMatch(other -> same(other.getName(), other.getEdition(), character.getName(),
								character.getEdition()));
				if (!kept && !permitted(permissions.getCharacter(), character.getName(), character.getEdition())) {
					return "Permission(s) missing: characters";
				}
			}
		}

		// monsters without entities get removed automatically, round permissions already allow changing all entities
		if (!permissions.isMonsters() && !(permissions.isScenario() && scenarioChanged) && !permissions.isRound()) {
			for (GameMonsterModel monster : game.getMonsters()) {
				boolean kept = gameUpdate.getMonsters().stream()
						.anyMatch(other -> same(other.getName(), other.getEdition(), monster.getName(),
								monster.getEdition()));
				if (!kept && !monster.getEntities().isEmpty()
						&& !permitted(permissions.getMonster(), monster.getName(), monster.getEdition())) {
					return "Permission(s) missing: monsters";
				}
			}
		}

		return null;
	}

	private static boolean permitted(List<Identifier> identifiers, String name, String edition) {
		return identifiers != null && identifiers.stream()
				.anyMatch(identifier -> same(identifier.getName(), identifier.getEdition(), name, edition));
	}

	private static boolean same(String name, String edition, String otherName, String otherEdition) {
		return name != null && name.equals(otherName) && edition != null && edition.equals(otherEdition);
	}

}
