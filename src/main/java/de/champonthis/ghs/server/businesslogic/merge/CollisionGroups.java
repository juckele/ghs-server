package de.champonthis.ghs.server.businesslogic.merge;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The collision groups of the Multi-User Resilience design: sets of paths in the game state that the merge treats
 * as one thing. Two changes collide when both changed something in the same group since their base.
 * <p>
 * {@link #ROWS} is the design's table, row by row and in its order. A change belongs to the first row with a
 * route that fits its path; where a later row covers paths an earlier, broader row would also fit, the earlier
 * row's route leaves them out ({@code except}). A route's name is built from the identities of the entries the
 * path runs through, so the same thing gets the same name in every diff.
 */
public final class CollisionGroups {

	/**
	 * How the changes of a group merge.
	 */
	public enum Rule {
		/**
		 * If only one side changed the group, its change lands, the value at the route's copy path taken whole. If
		 * both did, the update is rejected.
		 */
		VALUE,
		/**
		 * As {@link #VALUE}, for an entry being there. A removal also claims everything inside the entry, except
		 * the removal of a dead standee, summon or objective entity, which claims only its health and its
		 * {@code dead} flag besides its presence.
		 */
		PRESENCE,
		/**
		 * Amounts: the update's difference is added to the current numbers, so two changes don't collide. Removing
		 * a row, or emptying the list, claims the row.
		 */
		COUNTER
	}

	/**
	 * A condition on a route beyond its pattern.
	 */
	public enum Condition {
		/** Neither side holds a list or an object at the copy path. */
		SCALAR,
		/** The bound {@code party} is the current party, the base's {@code party}. */
		CURRENT_PARTY,
		/** The bound {@code party} is another party. */
		OTHER_PARTY
	}

	/**
	 * One kind of path in a row, and the group name it gets.
	 */
	public record Route(PathPattern pattern, String name, Rule rule, String var, Set<String> only, Set<String> except,
			Condition condition) {

		/** Fits only if {@code var} is one of the values. */
		Route only(String var, Set<String> values) {
			return new Route(pattern, name, rule, var, values, except, condition);
		}

		/** Fits only if {@code var} is none of the values. */
		Route except(String var, Set<String> values) {
			return new Route(pattern, name, rule, var, only, values, condition);
		}

		Route when(Condition condition) {
			return new Route(pattern, name, rule, var, only, except, condition);
		}

		Optional<PathPattern.Match> match(JsonPath path, JsonObject base, JsonObject other) {
			Optional<PathPattern.Match> match = pattern.match(path);
			if (match.isEmpty()) {
				return match;
			}
			String value = var != null ? match.get().get(var) : null;
			if ((only != null && !only.contains(value)) || (except != null && except.contains(value))) {
				return Optional.empty();
			}
			if (condition != null && !holds(condition, match.get(), path.prefix(match.get().length()), base, other)) {
				return Optional.empty();
			}
			return match;
		}

		String name(PathPattern.Match match) {
			String result = name;
			for (Map.Entry<String, String> binding : match.bindings().entrySet()) {
				result = result.replace("{" + binding.getKey() + "}", binding.getValue()).replace(
						"<" + binding.getKey() + ">", binding.getValue());
			}
			return result;
		}

	}

	/**
	 * A row of the design's table.
	 *
	 * @param group  the row's group name, as the design's table writes it
	 * @param routes the paths it covers
	 */
	public record Row(String group, List<Route> routes) {
	}

	/**
	 * A change and the group it belongs to.
	 *
	 * @param change   the change
	 * @param row      the row it fits
	 * @param group    the group's name
	 * @param rule     how the group merges
	 * @param copyPath what the merge copies from the update when the change lands: the change's path up to the
	 *                 value that is taken whole
	 */
	public record Touch(Change change, Row row, String group, Rule rule, JsonPath copyPath) {
	}

	/**
	 * Set by the server or the model's format, never diffed. {@code seed} is not diffed either, the merge takes it
	 * from the latest update that advanced it.
	 */
	public static final Set<String> BOOKKEEPING = Set.of("revision", "revisionOffset", "server", "serverPing",
			"playSeconds", "version", "seed");

	/**
	 * Top-level fields that are twins of a field of the current party. During play the top-level copy is the live
	 * one.
	 */
	public static final Set<String> PARTY_TWINS = Set.of("edition", "conditions", "battleGoalEditions",
			"filteredBattleGoals", "unlockedCharacters", "level", "levelCalculation", "levelAdjustment",
			"bonusAdjustment", "ge5Player", "playerCount", "solo");

	// party fields with groups of their own, in later rows
	private static final Set<String> PARTY_LOOT = Set.of("loot", "factionReputation");
	private static final Set<String> PARTY_LOOT_DECK = Set.of("lootDeckEnhancements", "lootDeckFixed",
			"lootDeckSections");
	private static final Set<String> PARTY_OWN_GROUPS = Set.of("loot", "factionReputation", "townGuardDeck",
			"lootDeckEnhancements", "lootDeckFixed", "lootDeckSections");

	// figure fields with groups of their own, in later rows
	private static final Set<String> TURN = Set.of("active", "off");
	private static final Set<String> SUMMON_TURN = Set.of("active", "afterTurnActive");
	private static final Set<String> CHARACTER_DECK = Set.of("attackModifierDeck");
	private static final Set<String> MONSTER_ABILITY_DECK = Set.of("ability", "abilities", "revealedAbilities",
			"lastDraw", "drawExtra", "abilityVisible");

	public static final List<Row> ROWS = List.of(
			row("turn",
					value("state/**", "turn"),
					value("round/**", "turn"),
					value("roundResets/**", "turn"),
					value("roundResetsHidden/**", "turn"),
					// the order of figures; a figure added or removed is a presence change
					value("figures", "turn"),
					value("characters/{figure}/<field>/**", "turn").only("field", TURN),
					value("monsters/{figure}/<field>/**", "turn").only("field", TURN),
					value("monsters/{figure}/entities/{entity}/<field>/**", "turn").only("field", TURN),
					value("objectiveContainers/{figure}/<field>/**", "turn").only("field", TURN),
					value("objectiveContainers/{figure}/entities/{entity}/<field>/**", "turn").only("field", TURN),
					value("characters/{figure}/summons/{entity}/<field>/**", "turn").only("field", SUMMON_TURN)),

			row("presence:<figure>, presence:<figure>/<entity>",
					presence("figures/{figure}", "presence:{figure}"),
					presence("characters/{figure}", "presence:{figure}"),
					presence("monsters/{figure}", "presence:{figure}"),
					presence("objectiveContainers/{figure}", "presence:{figure}"),
					presence("monsters/{figure}/entities/{entity}", "presence:{figure}/{entity}"),
					presence("characters/{figure}/summons/{entity}", "presence:{figure}/{entity}"),
					presence("objectiveContainers/{figure}/entities/{entity}", "presence:{figure}/{entity}")),

			row("value:<figure>/<field>",
					value("characters/{figure}/<field>", "value:{figure}/<field>").except("field", CHARACTER_DECK)
							.when(Condition.SCALAR),
					value("monsters/{figure}/<field>", "value:{figure}/<field>").except("field", MONSTER_ABILITY_DECK)
							.when(Condition.SCALAR),
					value("objectiveContainers/{figure}/<field>", "value:{figure}/<field>").when(Condition.SCALAR)),

			row("value:<figure>/<entity>/<field>",
					value("monsters/{figure}/entities/{entity}/<field>", "value:{figure}/{entity}/<field>")
							.when(Condition.SCALAR),
					value("characters/{figure}/summons/{entity}/<field>", "value:{figure}/{entity}/<field>")
							.when(Condition.SCALAR),
					value("objectiveContainers/{figure}/entities/{entity}/<field>", "value:{figure}/{entity}/<field>")
							.when(Condition.SCALAR)),

			// a list matched by identity that has to be compared whole lands here too, see ListMatching
			row("value:<…>/<field> for lists and objects",
					value("characters/{figure}/<field>/**", "value:{figure}/<field>").except("field", CHARACTER_DECK),
					value("monsters/{figure}/<field>/**", "value:{figure}/<field>").except("field",
							MONSTER_ABILITY_DECK),
					value("objectiveContainers/{figure}/<field>/**", "value:{figure}/<field>"),
					value("monsters/{figure}/entities/{entity}/<field>/**", "value:{figure}/{entity}/<field>"),
					value("characters/{figure}/summons/{entity}/<field>/**", "value:{figure}/{entity}/<field>"),
					value("objectiveContainers/{figure}/entities/{entity}/<field>/**",
							"value:{figure}/{entity}/<field>")),

			row("condition:<…>/<name>",
					value("characters/{figure}/entityConditions/{name}/**", "condition:{figure}/{name}"),
					value("monsters/{figure}/entities/{entity}/entityConditions/{name}/**",
							"condition:{figure}/{entity}/{name}"),
					value("characters/{figure}/summons/{entity}/entityConditions/{name}/**",
							"condition:{figure}/{entity}/{name}"),
					value("objectiveContainers/{figure}/entities/{entity}/entityConditions/{name}/**",
							"condition:{figure}/{entity}/{name}")),

			row("value:party/<field>",
					value("party/<field>/**", "value:party/<field>").except("field", PARTY_OWN_GROUPS),
					value("parties/{party}/<field>/**", "value:party/<field>").except("field", PARTY_OWN_GROUPS)
							.when(Condition.CURRENT_PARTY),
					value("<field>/**", "value:party/<field>").only("field", PARTY_TWINS)),

			row("value:party/loot/<type>, value:party/factionReputation/<faction>",
					value("party/<field>/<key>/**", "value:party/<field>/<key>").only("field", PARTY_LOOT),
					value("parties/{party}/<field>/<key>/**", "value:party/<field>/<key>").only("field", PARTY_LOOT)
							.when(Condition.CURRENT_PARTY),
					// only if one side holds something other than an object there, else the diff goes by key
					value("party/<field>", "value:party/<field>").only("field", PARTY_LOOT),
					value("parties/{party}/<field>", "value:party/<field>").only("field", PARTY_LOOT)
							.when(Condition.CURRENT_PARTY)),

			row("deck:town-guard",
					value("party/townGuardDeck/**", "deck:town-guard"),
					value("parties/{party}/townGuardDeck/**", "deck:town-guard").when(Condition.CURRENT_PARTY)),

			row("presence:parties/<id>, value:parties/<id>",
					presence("parties/{party}", "presence:parties/{party}"),
					value("parties/{party}/**", "value:parties/{party}").when(Condition.OTHER_PARTY)),

			row("deck:monster-am, deck:ally-am",
					value("monsterAttackModifierDeck/**", "deck:monster-am"),
					value("allyAttackModifierDeck/**", "deck:ally-am")),

			row("deck:<character>-am",
					value("characters/{figure}/attackModifierDeck/**", "deck:{figure}-am")),

			row("deck:<monster>-ability",
					value("monsters/{figure}/<field>/**", "deck:{figure}-ability").only("field", MONSTER_ABILITY_DECK)),

			row("deck:loot",
					value("lootDeck/**", "deck:loot"),
					value("lootDeckEnhancements/**", "deck:loot"),
					value("lootDeckFixed/**", "deck:loot"),
					value("lootDeckSections/**", "deck:loot"),
					value("party/<field>/**", "deck:loot").only("field", PARTY_LOOT_DECK),
					value("parties/{party}/<field>/**", "deck:loot").only("field", PARTY_LOOT_DECK)
							.when(Condition.CURRENT_PARTY)),

			row("deck:challenge",
					value("challengeDeck/**", "deck:challenge")),

			row("element:<type>",
					value("elementBoard/{type}/**", "element:{type}")),

			row("counter:<identifier>",
					counter("entitiesCounter/{identifier}/**", "counter:{identifier}")),

			row("scenario",
					value("scenario/**", "scenario"),
					value("sections/**", "scenario"),
					value("scenarioRules/**", "scenario"),
					value("appliedScenarioRules/**", "scenario"),
					value("discardedScenarioRules/**", "scenario"),
					value("activeScenarioRules/**", "scenario"),
					value("finish/**", "scenario"),
					value("eventDraw/**", "scenario")),

			row("value:game/<field>",
					value("<field>/**", "value:game/<field>")));

	private CollisionGroups() {
	}

	/**
	 * The group of a change between {@code base} and {@code other}: the first row with a route that fits.
	 */
	public static Touch groupOf(Change change, JsonObject base, JsonObject other) {
		for (Row row : ROWS) {
			for (Route route : row.routes()) {
				Optional<PathPattern.Match> match = route.match(change.path(), base, other);
				if (match.isPresent()) {
					return new Touch(change, row, route.name(match.get()), route.rule(),
							change.path().prefix(match.get().length()));
				}
			}
		}
		throw new IllegalStateException("no collision group for " + change);
	}

	/**
	 * The current party's id, as the base has it, else as the other game state has it.
	 */
	static String currentPartyId(JsonObject base, JsonObject other) {
		JsonElement id = JsonTrees.get(base, JsonPath.parse("party/id"));
		if (id == null) {
			id = JsonTrees.get(other, JsonPath.parse("party/id"));
		}
		if (id == null || !id.isJsonPrimitive()) {
			return null;
		}
		JsonObject entry = new JsonObject();
		entry.add("id", id);
		// the same text the parties list names entries by
		return ListMatching.at(JsonPath.parse("parties")).orElseThrow().key().apply(entry);
	}

	private static boolean holds(Condition condition, PathPattern.Match match, JsonPath copyPath, JsonObject base,
			JsonObject other) {
		return switch (condition) {
		case SCALAR -> !isContainer(JsonTrees.get(base, copyPath)) && !isContainer(JsonTrees.get(other, copyPath));
		case CURRENT_PARTY -> match.get("party").equals(currentPartyId(base, other));
		case OTHER_PARTY -> !match.get("party").equals(currentPartyId(base, other));
		};
	}

	private static boolean isContainer(JsonElement element) {
		return element != null && (element.isJsonArray() || element.isJsonObject());
	}

	private static Row row(String group, Route... routes) {
		return new Row(group, List.of(routes));
	}

	private static Route value(String pattern, String name) {
		return new Route(PathPattern.of(pattern), name, Rule.VALUE, null, null, null, null);
	}

	private static Route presence(String pattern, String name) {
		return new Route(PathPattern.of(pattern), name, Rule.PRESENCE, null, null, null, null);
	}

	private static Route counter(String pattern, String name) {
		return new Route(PathPattern.of(pattern), name, Rule.COUNTER, null, null, null, null);
	}

}
