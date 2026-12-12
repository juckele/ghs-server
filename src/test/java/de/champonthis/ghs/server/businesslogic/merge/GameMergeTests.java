package de.champonthis.ghs.server.businesslogic.merge;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The merge, at least one test per row of the collision groups table, each with a merge of different groups and a
 * rejection of the same group. The edits are written {@code path=json} (single quotes for double) or
 * {@code -path} for a removal, on {@code merge/small-game.json}.
 */
class GameMergeTests {

	private static final JsonObject SMALL = load("merge/small-game.json");
	private static final JsonObject RECORDED = load("merge/recorded-game.json");

	private static final String GUARD = "monsters/[gh-bandit-guard]";
	private static final String GUARD_1 = GUARD + "/entities/[1]";
	private static final String GUARD_2 = GUARD + "/entities/[2]";
	private static final String GUARD_3 = GUARD + "/entities/[3]";
	private static final String BRUTE = "characters/[gh-brute]";
	private static final String MINDTHIEF = "characters/[gh-mindthief]";
	private static final String RAT = MINDTHIEF + "/summons/[s1]";
	private static final String DOOR = "objectiveContainers/[o1]";
	private static final String POISON = "{'name':'poison','value':1,'state':'normal'}";
	private static final String WOUND = "{'name':'wound','value':1,'state':'normal'}";
	private static final String LIVING_BONES = "{'edition':'gh','name':'living-bones','entities':[]}";

	static JsonObject load(String resource) {
		try (InputStream in = GameMergeTests.class.getClassLoader().getResourceAsStream(resource)) {
			return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static JsonObject edit(JsonObject game, String... edits) {
		JsonObject edited = game.deepCopy();
		for (String edit : edits) {
			boolean done;
			if (edit.startsWith("-")) {
				done = JsonTrees.set(edited, JsonPath.parse(edit.substring(1)), null, null);
			} else {
				int equals = edit.indexOf('=');
				JsonElement value = JsonParser.parseString(edit.substring(equals + 1).replace('\'', '"'));
				done = JsonTrees.set(edited, JsonPath.parse(edit.substring(0, equals)), value, null);
			}
			assertThat(done).as(edit).isTrue();
		}
		return edited;
	}

	private static JsonObject small(String... edits) {
		return edit(SMALL, edits);
	}

	private static String[] concat(String[] a, String[] b) {
		List<String> all = new ArrayList<>(List.of(a));
		all.addAll(List.of(b));
		return all.toArray(String[]::new);
	}

	private static JsonObject merges(JsonObject base, JsonObject update, JsonObject current,
			String... changedGroups) {
		MergeResult result = GameMerge.merge(base, update, current);
		assertThat(result).isInstanceOf(MergeResult.Merged.class);
		MergeResult.Merged merged = (MergeResult.Merged) result;
		assertThat(merged.changedGroups()).containsExactly(changedGroups);
		return merged.game();
	}

	private static JsonObject merges(JsonObject update, JsonObject current, String... changedGroups) {
		return merges(SMALL, update, current, changedGroups);
	}

	/**
	 * Asserts that the update's and the current game state's edits both land, as if made one after the other.
	 */
	private static void mergesBoth(String[] updateEdits, String[] currentEdits, String... changedGroups) {
		assertThat(merges(small(updateEdits), small(currentEdits), changedGroups))
				.isEqualTo(small(concat(currentEdits, updateEdits)));
	}

	private static void rejects(JsonObject base, JsonObject update, JsonObject current, String... collidedGroups) {
		MergeResult result = GameMerge.merge(base, update, current);
		assertThat(result).isInstanceOf(MergeResult.Rejected.class);
		assertThat(((MergeResult.Rejected) result).collidedGroups()).containsExactly(collidedGroups);
	}

	private static void rejects(JsonObject update, JsonObject current, String... collidedGroups) {
		rejects(SMALL, update, current, collidedGroups);
	}

	private static void rejects(String[] updateEdits, String[] currentEdits, String... collidedGroups) {
		rejects(small(updateEdits), small(currentEdits), collidedGroups);
	}

	private static String[] edits(String... edits) {
		return edits;
	}

	private static JsonElement at(JsonObject game, String path) {
		return JsonTrees.get(game, JsonPath.parse(path));
	}

	private static JsonArray reversed(JsonElement list) {
		JsonArray reversed = new JsonArray();
		list.getAsJsonArray().forEach(entry -> reversed.add(entry));
		List<JsonElement> entries = new ArrayList<>(reversed.asList());
		Collections.reverse(entries);
		JsonArray result = new JsonArray();
		entries.forEach(result::add);
		return result;
	}

	private static List<String> keys(JsonObject game, String listPath, String field) {
		List<String> keys = new ArrayList<>();
		at(game, listPath).getAsJsonArray().forEach(entry -> keys.add(entry.isJsonPrimitive() ? entry.getAsString()
				: entry.getAsJsonObject().get(field).getAsString()));
		return keys;
	}

	@Test
	void theTableHasTheDesignsRowsInItsOrder() {
		assertThat(CollisionGroups.ROWS.stream().map(CollisionGroups.Row::group)).containsExactly(
				"turn",
				"presence:<figure>, presence:<figure>/<entity>",
				"value:<figure>/<field>",
				"value:<figure>/<entity>/<field>",
				"value:<…>/<field> for lists and objects",
				"condition:<…>/<name>",
				"value:party/<field>",
				"value:party/loot/<type>, value:party/factionReputation/<faction>",
				"deck:town-guard",
				"presence:parties/<id>, value:parties/<id>",
				"deck:monster-am, deck:ally-am",
				"deck:<character>-am",
				"deck:<monster>-ability",
				"deck:loot",
				"deck:challenge",
				"element:<type>",
				"counter:<identifier>",
				"scenario",
				"value:game/<field>");
	}

	// row: turn

	@Test
	void turnChangesMergeWithOtherGroupsAndCollideWithEachOther() {
		String[] endTurn = edits(BRUTE + "/active=false", MINDTHIEF + "/active=true");
		mergesBoth(endTurn, edits(GUARD_1 + "/health=4"), "turn");
		// even on different figures
		rejects(endTurn, edits(DOOR + "/off=true"), "turn");
		rejects(endTurn, edits(GUARD_2 + "/active=true"), "turn");
		rejects(edits("round=3", "state='draw'"), edits(RAT + "/afterTurnActive=true"), "turn");
		rejects(edits("roundResets=[1]"), edits(DOOR + "/entities/[e1]/active=true"), "turn");
	}

	@Test
	void figureOrderIsATurnChange() {
		JsonObject sorted = small("figures=['gh-bandit-guard','gh-brute','gh-mindthief','objective-o1']");
		JsonObject added = small("figures/[gh-living-bones]='gh-living-bones'",
				"monsters/[gh-living-bones]=" + LIVING_BONES);
		JsonObject merged = merges(sorted, added, "turn");
		assertThat(keys(merged, "figures", null))
				.containsExactly("gh-bandit-guard", "gh-brute", "gh-mindthief", "objective-o1", "gh-living-bones");
		// the other way round: the added figure goes next to its neighbour in the update
		merged = merges(added, sorted, "presence:gh-living-bones");
		assertThat(keys(merged, "figures", null))
				.containsExactly("gh-bandit-guard", "gh-brute", "gh-mindthief", "objective-o1", "gh-living-bones");
		// dragging a figure collides with a re-sort
		rejects(sorted, small("figures=['gh-mindthief','gh-brute','gh-bandit-guard','objective-o1']"), "turn");
	}

	// row: presence:<figure>, presence:<figure>/<entity>

	@Test
	void presenceOfDifferentEntriesMergesAndOfTheSameCollides() {
		String guard4 = GUARD + "/entities/[4]={'number':4,'type':'normal','health':5,'maxHealth':5}";
		String eliteGuard4 = GUARD + "/entities/[4]={'number':4,'type':'elite','health':9,'maxHealth':9}";
		String guard5 = GUARD + "/entities/[5]={'number':5,'type':'normal','health':5,'maxHealth':5}";
		JsonObject merged = merges(small(guard4), small(guard5), "presence:gh-bandit-guard/4");
		assertThat(keys(merged, GUARD + "/entities", "number")).containsExactly("1", "2", "3", "4", "5");
		rejects(edits(guard4), edits(eliteGuard4), "presence:gh-bandit-guard/4");

		// figures: one player adds a monster while another removes a character
		String[] addMonster = edits("figures/[gh-living-bones]='gh-living-bones'",
				"monsters/[gh-living-bones]=" + LIVING_BONES);
		String[] removeMindthief = edits("-figures/[gh-mindthief]", "-" + MINDTHIEF);
		mergesBoth(addMonster, removeMindthief, "presence:gh-living-bones");
		rejects(removeMindthief, removeMindthief, "presence:gh-mindthief");

		// summons and objective entities
		String rat2 = MINDTHIEF + "/summons/[s2]={'uuid':'s2','name':'rat-swarm','health':3}";
		mergesBoth(edits(rat2), edits("-" + DOOR + "/entities/[e1]"), "presence:gh-mindthief/s2");
		rejects(edits(rat2), edits(rat2), "presence:gh-mindthief/s2");
	}

	@Test
	void aRemovalClaimsEverythingInsideWhatItRemoves() {
		rejects(edits(GUARD_2 + "/health=8"), edits("-" + GUARD_2), "value:gh-bandit-guard/2/health");
		rejects(edits("-" + GUARD_2), edits(GUARD_2 + "/entityConditions/[poison]=" + POISON),
				"presence:gh-bandit-guard/2");
		rejects(edits(RAT + "/health=1"), edits("-figures/[gh-mindthief]", "-" + MINDTHIEF),
				"value:gh-mindthief/s1/health");
		rejects(edits("-figures/[gh-mindthief]", "-" + MINDTHIEF), edits(MINDTHIEF + "/active=true"),
				"presence:gh-mindthief");
		// but nothing outside it
		mergesBoth(edits("-" + GUARD_2), edits(GUARD_1 + "/health=1"), "presence:gh-bandit-guard/2");
	}

	/**
	 * Identical changes collide by design: two clients that each remove the same dead standee, as each client's
	 * automatic removal can, get the later removal rejected, though the game ends up as both wanted.
	 */
	@Test
	void twoRemovalsOfTheSameDeadStandeeCollide() {
		JsonObject removal = small("-" + GUARD_3);
		rejects(removal, removal, "presence:gh-bandit-guard/3");
	}

	@Test
	void removingADeadStandeeLandsEvenIfItWasMarkedMeanwhile() {
		JsonObject removal = small("-" + GUARD_3);
		JsonObject poisoned = small(GUARD_3 + "/entityConditions/[poison]=" + POISON);
		assertThat(at(merges(removal, poisoned, "presence:gh-bandit-guard/3"), GUARD_3)).isNull();
		// either way round
		assertThat(at(merges(poisoned, removal, "condition:gh-bandit-guard/3/poison"), GUARD_3)).isNull();
		// a heal or an undo of the kill collides, they change its health
		rejects(removal, small(GUARD_3 + "/health=2", GUARD_3 + "/dead=false"), "presence:gh-bandit-guard/3");
		rejects(small(GUARD_3 + "/health=2"), removal, "value:gh-bandit-guard/3/health");
		// a living standee's removal claims its conditions
		rejects(edits("-" + GUARD_1), edits(GUARD_1 + "/entityConditions/[poison]=" + POISON),
				"presence:gh-bandit-guard/1");
	}

	// row: value:<figure>/<field>

	@Test
	void figureFields() {
		mergesBoth(edits(BRUTE + "/health=8"), edits(BRUTE + "/experience=4"), "value:gh-brute/health");
		// the later update is rejected even when both lower the same health the same way
		rejects(edits(BRUTE + "/health=8"), edits(BRUTE + "/health=8"), "value:gh-brute/health");
		mergesBoth(edits(GUARD + "/level=3"), edits(GUARD + "/isAlly=true"), "value:gh-bandit-guard/level");
		rejects(edits(GUARD + "/level=3"), edits(GUARD + "/level=4"), "value:gh-bandit-guard/level");
		mergesBoth(edits(DOOR + "/health=3"), edits(BRUTE + "/health=3"), "value:objective-o1/health");
		rejects(edits(DOOR + "/health=3"), edits(DOOR + "/health=2"), "value:objective-o1/health");
		// a field the server doesn't model
		mergesBoth(edits(BRUTE + "/fullView=true"), edits(BRUTE + "/health=1"), "value:gh-brute/fullView");
		rejects(edits(BRUTE + "/fullView=true"), edits(BRUTE + "/fullView=false"), "value:gh-brute/fullView");
	}

	// row: value:<figure>/<entity>/<field>

	@Test
	void entityFields() {
		mergesBoth(edits(GUARD_1 + "/health=4"), edits(GUARD_2 + "/health=4"), "value:gh-bandit-guard/1/health");
		rejects(edits(GUARD_1 + "/health=4"), edits(GUARD_1 + "/health=3"), "value:gh-bandit-guard/1/health");
		mergesBoth(edits(RAT + "/health=2"), edits(DOOR + "/entities/[e1]/health=2"), "value:gh-mindthief/s1/health");
		rejects(edits(RAT + "/health=2"), edits(RAT + "/health=1"), "value:gh-mindthief/s1/health");
		rejects(edits(DOOR + "/entities/[e1]/health=2"), edits(DOOR + "/entities/[e1]/health=1"),
				"value:objective-o1/e1/health");
		mergesBoth(edits(GUARD_1 + "/marker='red'"), edits(GUARD_1 + "/health=1"), "value:gh-bandit-guard/1/marker");
	}

	// row: value:<…>/<field> for lists and objects

	@Test
	void listAndObjectFieldsAreTakenWhole() {
		mergesBoth(edits(BRUTE + "/immunities=['poison']"), edits(BRUTE + "/progress/gold=20"),
				"value:gh-brute/immunities");
		// different keys of one object still collide
		rejects(edits(BRUTE + "/progress/gold=15"), edits(BRUTE + "/progress/experience=45"),
				"value:gh-brute/progress");
		rejects(edits(GUARD_1 + "/markers=['a']"), edits(GUARD_1 + "/markers=['b']"),
				"value:gh-bandit-guard/1/markers");
		mergesBoth(edits(GUARD + "/tags=['x']"), edits(GUARD_1 + "/markers=['b']"), "value:gh-bandit-guard/tags");
		// the whole value is the update's
		JsonObject merged = merges(small(BRUTE + "/progress/gold=15"), small(BRUTE + "/health=1"),
				"value:gh-brute/progress");
		assertThat(at(merged, BRUTE + "/progress"))
				.isEqualTo(at(small(BRUTE + "/progress/gold=15"), BRUTE + "/progress"));
	}

	@Test
	void aMatchedListThatCanOnlyBeComparedWholeIsTakenWholeAndClaimsItsEntries() {
		// two standees numbered 1 can't be told apart
		JsonObject base = edit(SMALL, GUARD + "/entities=[{'number':1,'health':5},{'number':1,'health':5}]");
		JsonObject update = edit(SMALL, GUARD + "/entities=[{'number':1,'health':4},{'number':1,'health':5}]");
		assertThat(at(merges(base, update, edit(base, BRUTE + "/health=1"), "value:gh-bandit-guard/entities"),
				GUARD + "/entities")).isEqualTo(at(update, GUARD + "/entities"));
		JsonObject renumbered = edit(SMALL, GUARD + "/entities=[{'number':1,'health':5},{'number':2,'health':5}]");
		rejects(base, update, renumbered, "value:gh-bandit-guard/entities");
	}

	// row: condition:<…>/<name>

	@Test
	void conditions() {
		JsonObject merged = merges(small(GUARD_1 + "/entityConditions/[wound]=" + WOUND),
				small(GUARD_1 + "/entityConditions/[poison]=" + POISON), "condition:gh-bandit-guard/1/wound");
		assertThat(keys(merged, GUARD_1 + "/entityConditions", "name")).containsExactly("poison", "wound");
		rejects(edits(GUARD_1 + "/entityConditions/[poison]=" + POISON),
				edits(GUARD_1 + "/entityConditions/[poison]=" + POISON), "condition:gh-bandit-guard/1/poison");
		rejects(edits(BRUTE + "/entityConditions/[poison]/state='expire'"),
				edits("-" + BRUTE + "/entityConditions/[poison]"), "condition:gh-brute/poison");
		mergesBoth(edits(RAT + "/entityConditions/[wound]=" + WOUND), edits("-" + BRUTE + "/entityConditions/[poison]"),
				"condition:gh-mindthief/s1/wound");
		rejects(edits(DOOR + "/entities/[e1]/entityConditions/[wound]=" + WOUND),
				edits(DOOR + "/entities/[e1]/entityConditions/[wound]=" + WOUND), "condition:objective-o1/e1/wound");
	}

	// row: value:party/<field>

	@Test
	void partyFieldsInBothCopiesAndTheirTwins() {
		mergesBoth(edits("party/reputation=1", "parties/[0]/reputation=1"),
				edits("party/prosperity=2", "parties/[0]/prosperity=2"), "value:party/reputation");
		rejects(edits("party/reputation=1", "parties/[0]/reputation=1"), edits("party/reputation=-1"),
				"value:party/reputation");
		// either copy
		rejects(edits("parties/[0]/notes='a'"), edits("party/notes='b'"), "value:party/notes");
		// the top-level twin is the same group
		mergesBoth(edits("level=3"), edits("party/prosperity=2"), "value:party/level");
		rejects(edits("level=3"), edits("party/level=3"), "value:party/level");
		rejects(edits("solo=true"), edits("party/solo=false"), "value:party/solo");
	}

	@Test
	void switchingThePartyClaimsEveryPartyGroup() {
		JsonObject other = SMALL.getAsJsonArray("parties").get(1).getAsJsonObject();
		String[] switchParty = edits("party=" + other, "edition='gh'", "level=1");
		mergesBoth(switchParty, edits(GUARD_1 + "/health=1"), "value:party/level", "value:party/id",
				"value:party/name", "value:party/reputation", "value:party/prosperity", "value:party/loot/lumber",
				"value:party/loot/metal", "value:party/factionReputation/merchants",
				"value:party/factionReputation/military", "deck:town-guard", "deck:loot",
				"value:party/achievementsList");
		// the party's notes are the same in both parties, a switch still claims them
		rejects(switchParty, edits("party/notes='b'"), "value:party/id");
		rejects(switchParty, edits("parties/[1]/name='Renamed'"), "value:party/id");
	}

	// row: value:party/loot/<type>, value:party/factionReputation/<faction>

	@Test
	void partyLootAndFactionReputationByKey() {
		mergesBoth(edits("party/loot/lumber=2", "parties/[0]/loot/lumber=2"),
				edits("party/loot/metal=1", "parties/[0]/loot/metal=1"), "value:party/loot/lumber");
		rejects(edits("party/loot/lumber=2"), edits("parties/[0]/loot/lumber=3"), "value:party/loot/lumber");
		mergesBoth(edits("party/factionReputation/merchants=1"), edits("party/factionReputation/military=1"),
				"value:party/factionReputation/merchants");
		rejects(edits("party/factionReputation/merchants=1"), edits("party/factionReputation/merchants=2"),
				"value:party/factionReputation/merchants");
		// a new key
		mergesBoth(edits("party/loot/hide=1"), edits("party/loot/lumber=0"), "value:party/loot/hide");
	}

	// row: deck:town-guard

	@Test
	void townGuardDeck() {
		mergesBoth(edits("party/townGuardDeck/current=0"), edits("party/reputation=1"), "deck:town-guard");
		// a draw and a shuffle
		rejects(edits("party/townGuardDeck/current=0"), edits("party/townGuardDeck/cards=['minus1','plus1']"),
				"deck:town-guard");
	}

	// row: presence:parties/<id>, value:parties/<id>

	@Test
	void otherParties() {
		String newParty = "parties/[2]={'id':2,'name':'New party'}";
		mergesBoth(edits("parties/[1]/name='Renamed'"), edits(newParty), "value:parties/1");
		// taken whole
		rejects(edits("parties/[1]/name='Renamed'"), edits("parties/[1]/reputation=4"), "value:parties/1");
		rejects(edits(newParty), edits(newParty), "presence:parties/2");
		rejects(edits("-parties/[1]"), edits("parties/[1]/reputation=4"), "presence:parties/1");
	}

	// row: deck:monster-am, deck:ally-am

	@Test
	void monsterAndAllyAttackModifierDecks() {
		mergesBoth(edits("monsterAttackModifierDeck/current=0"), edits("allyAttackModifierDeck/current=0"),
				"deck:monster-am");
		rejects(edits("monsterAttackModifierDeck/current=0"),
				edits("monsterAttackModifierDeck/cards=['zero','minus1','plus1']"), "deck:monster-am");
		rejects(edits("allyAttackModifierDeck/current=0"), edits("allyAttackModifierDeck/current=1"), "deck:ally-am");
	}

	// row: deck:<character>-am

	@Test
	void characterAttackModifierDecks() {
		mergesBoth(edits(BRUTE + "/attackModifierDeck/current=0"), edits(MINDTHIEF + "/attackModifierDeck/current=0"),
				"deck:gh-brute-am");
		rejects(edits(BRUTE + "/attackModifierDeck/current=0"),
				edits(BRUTE + "/attackModifierDeck/cards=['plus1','minus1','zero','curse']"), "deck:gh-brute-am");
	}

	// row: deck:<monster>-ability

	@Test
	void monsterAbilityDecks() {
		String[] draw = edits(GUARD + "/ability=1", GUARD + "/lastDraw=0");
		mergesBoth(draw, edits(GUARD_1 + "/health=1"), "deck:gh-bandit-guard-ability");
		// a draw and a shuffle
		rejects(draw, edits(GUARD + "/abilities=[2,3,0]", GUARD + "/ability=-1"), "deck:gh-bandit-guard-ability");
		rejects(edits(GUARD + "/abilityVisible=false"), edits(GUARD + "/revealedAbilities=[true]"),
				"deck:gh-bandit-guard-ability");
	}

	// row: deck:loot

	@Test
	void lootDeck() {
		mergesBoth(edits("lootDeck/current=0"), edits("party/loot/lumber=2"), "deck:loot");
		rejects(edits("lootDeck/current=0"), edits("lootDeck/current=1"), "deck:loot");
		// the party's copies are the same deck
		rejects(edits("lootDeckFixed=['lumber']"), edits("party/lootDeckFixed=['metal']"), "deck:loot");
		rejects(edits("lootDeckSections=['a']"), edits("parties/[0]/lootDeckSections=['b']"), "deck:loot");
	}

	// row: deck:challenge

	@Test
	void challengeDeck() {
		mergesBoth(edits("challengeDeck/current=1"), edits("elementBoard/[fire]/state='strong'"), "deck:challenge");
		rejects(edits("challengeDeck/current=1"), edits("challengeDeck/keep=[0]"), "deck:challenge");
	}

	// row: element:<type>

	@Test
	void elements() {
		mergesBoth(edits("elementBoard/[fire]/state='strong'"), edits("elementBoard/[ice]/state='strong'"),
				"element:fire");
		rejects(edits("elementBoard/[fire]/state='strong'"), edits("elementBoard/[fire]/state='waning'"),
				"element:fire");
	}

	// row: counter:<identifier>

	@Test
	void countersMergeAsAmounts() {
		String counter = "entitiesCounter/[monster/gh-bandit-guard]";
		// two kills of different standees both count
		JsonObject merged = merges(small(GUARD_1 + "/health=0", GUARD_1 + "/dead=true", counter + "/killed=2"),
				small(GUARD_2 + "/health=0", GUARD_2 + "/dead=true", counter + "/killed=2"),
				"value:gh-bandit-guard/1/health", "value:gh-bandit-guard/1/dead", "counter:monster/gh-bandit-guard");
		assertThat(at(merged, counter + "/killed").getAsInt()).isEqualTo(3);
		assertThat(at(merged, counter + "/total").getAsInt()).isEqualTo(3);
		assertThat(at(merged, GUARD_2 + "/dead").getAsBoolean()).isTrue();

		// a row both sides add
		String bones = "entitiesCounter/[monster/gh-living-bones]={'identifier':{'name':'living-bones','edition':'gh','type':'monster','marker':'','tags':[]},'total':%d,'killed':0}";
		merged = merges(small(bones.formatted(1)), small(bones.formatted(2)), "counter:monster/gh-living-bones");
		assertThat(at(merged, "entitiesCounter/[monster/gh-living-bones]/total").getAsInt()).isEqualTo(3);

		// emptying the list, as a scenario reset does, claims every row, new ones too
		rejects(edits("entitiesCounter=[]"), edits(counter + "/killed=2"), "counter:monster/gh-bandit-guard");
		rejects(edits("entitiesCounter=[]"), edits(bones.formatted(1)), "counter:monster/gh-living-bones");
		rejects(edits(counter + "/killed=2"), edits("entitiesCounter=[]"), "counter:monster/gh-bandit-guard");
		// so does removing a row
		rejects(edits("-" + counter), edits(counter + "/total=4"), "counter:monster/gh-bandit-guard");
		mergesBoth(edits("entitiesCounter=[]"), edits(GUARD_1 + "/health=1"), "counter:monster/gh-bandit-guard");
	}

	// row: scenario

	@Test
	void scenario() {
		mergesBoth(edits("scenario/revealedRooms=[1]"), edits(BRUTE + "/health=1"), "scenario");
		// coarse: the scenario, its rules and its finish are one group
		rejects(edits("finish={'success':true}"), edits("scenarioRules=[{'edition':'gh','scenario':'1','index':0}]"),
				"scenario");
		rejects(edits("eventDraw='a'"), edits("sections=[{'index':'2','edition':'gh'}]"), "scenario");
	}

	// row: value:game/<field>

	@Test
	void anyOtherTopLevelFieldTakenWhole() {
		mergesBoth(edits("aFieldTheServerDoesNotModel/x=2"), edits("ge5PlayerCapped=true"),
				"value:game/aFieldTheServerDoesNotModel");
		rejects(edits("gameClock=[{'clockIn':1}]"), edits("gameClock=[{'clockIn':2}]"), "value:game/gameClock");
		// a field added in a later version
		mergesBoth(edits("fromALaterVersion={'a':1}"), edits("totalSeconds=200"), "value:game/fromALaterVersion");
		rejects(edits("fromALaterVersion={'a':1}"), edits("fromALaterVersion={'b':1}"), "value:game/fromALaterVersion");
	}

	// bookkeeping

	@Test
	void bookkeepingIsNeverDiffedAndStaysTheCurrentGameStates() {
		JsonObject update = small("revision=11", "revisionOffset=1", "server=false", "serverPing=9",
				"playSeconds=200", "version=3", BRUTE + "/health=8");
		JsonObject current = small("revision=12", "playSeconds=150", "version=4", "serverPing=1");
		JsonObject merged = merges(update, current, "value:gh-brute/health");
		assertThat(merged).isEqualTo(edit(current, BRUTE + "/health=8"));
		rejects(update, small("revision=11", "playSeconds=200", BRUTE + "/health=7"), "value:gh-brute/health");
	}

	@Test
	void seedIsTakenFromTheLatestUpdateThatAdvancedIt() {
		assertThat(at(merges(small("seed=8"), small("seed=9")), "seed").getAsInt()).isEqualTo(8);
		assertThat(at(merges(small(BRUTE + "/health=1"), small("seed=9"), "value:gh-brute/health"), "seed").getAsInt())
				.isEqualTo(9);
	}

	// the merge as a whole

	@Test
	void anUpdateThatChangesNothingMergesToTheCurrentGameState() {
		JsonObject current = small(BRUTE + "/health=1");
		assertThat(merges(SMALL, current)).isEqualTo(current);
	}

	@Test
	void nothingPassedInIsChanged() {
		JsonObject base = SMALL.deepCopy();
		JsonObject update = small(BRUTE + "/health=8", "-" + GUARD_1);
		JsonObject current = small(GUARD_2 + "/health=1");
		JsonObject updateCopy = update.deepCopy();
		JsonObject currentCopy = current.deepCopy();
		GameMerge.merge(base, update, current);
		assertThat(base).isEqualTo(SMALL);
		assertThat(update).isEqualTo(updateCopy);
		assertThat(current).isEqualTo(currentCopy);
	}

	@Test
	void unknownFieldsSurvive() {
		JsonObject current = small(BRUTE + "/initiativeVisible=true", "aNewTopLevelField=[1,2]");
		JsonObject update = small(BRUTE + "/health=8", GUARD_1 + "/aNewStandeeField={'a':1}");
		JsonObject merged = merges(update, current, "value:gh-brute/health",
				"value:gh-bandit-guard/1/aNewStandeeField");
		assertThat(at(merged, BRUTE + "/initiativeVisible").getAsBoolean()).isTrue();
		assertThat(at(merged, "aNewTopLevelField")).isEqualTo(JsonParser.parseString("[1,2]"));
		assertThat(at(merged, "aFieldTheServerDoesNotModel/x").getAsInt()).isEqualTo(1);
		assertThat(at(merged, GUARD_1 + "/aNewStandeeField/a").getAsInt()).isEqualTo(1);
	}

	@Test
	void editsLandOnTheRightEntryAfterReordersAndRemovals() {
		// the current game state removed standee 1 and holds the others in another order
		JsonObject current = small("-" + GUARD_1,
				GUARD + "/entities=" + reversed(at(small("-" + GUARD_1), GUARD + "/entities")));
		JsonObject merged = merges(small(GUARD_2 + "/health=3"), current, "value:gh-bandit-guard/2/health");
		assertThat(keys(merged, GUARD + "/entities", "number")).containsExactly("3", "2");
		assertThat(at(merged, GUARD_2 + "/health").getAsInt()).isEqualTo(3);
		assertThat(at(merged, GUARD_3 + "/health").getAsInt()).isEqualTo(0);
		// characters reordered, as their list follows figures
		JsonObject resorted = small("characters=" + reversed(at(SMALL, "characters")));
		merged = merges(small(MINDTHIEF + "/health=2"), resorted, "value:gh-mindthief/health");
		assertThat(keys(merged, "characters", "name")).containsExactly("mindthief", "brute");
		assertThat(at(merged, MINDTHIEF + "/health").getAsInt()).isEqualTo(2);
		assertThat(at(merged, BRUTE + "/health").getAsInt()).isEqualTo(10);
	}

	@Test
	void severalChangesLandTogetherOrAreAllRejected() {
		String[] update = edits(BRUTE + "/health=8", "elementBoard/[fire]/state='strong'", GUARD_1 + "/health=4");
		mergesBoth(update, edits(GUARD_2 + "/health=1", "elementBoard/[ice]/state='strong'"), "value:gh-brute/health",
				"value:gh-bandit-guard/1/health", "element:fire");
		rejects(update, edits(GUARD_2 + "/health=1", "elementBoard/[fire]/state='waning'", GUARD_1 + "/health=1"),
				"value:gh-bandit-guard/1/health", "element:fire");
	}

	@Test
	void unexpectedShapesStillHaveAGroup() {
		JsonObject odd = small("party/loot=[1]", "parties/[0]/factionReputation=2", BRUTE + "/attackModifierDeck=1",
				"characters/[gh-brute]/entityConditions={'a':1}", "elementBoard/[fire]=3");
		List<String> groups = JsonDiff.diff(SMALL, odd, CollisionGroups.BOOKKEEPING).stream()
				.map(change -> CollisionGroups.groupOf(change, SMALL, odd).group()).toList();
		// fire without a type: the list can only be compared whole
		assertThat(groups).containsExactly("value:gh-brute/entityConditions", "deck:gh-brute-am",
				"value:game/elementBoard", "value:party/loot", "value:party/factionReputation");
		mergesBoth(edits("party/loot=[1]"), edits(BRUTE + "/health=1"), "value:party/loot");
	}

	// a game state recorded from the client: GH scenario 1, four characters, two rounds played

	@Test
	void recordedGameMergesCrossingEditsToDifferentGroups() {
		String guard = "monsters/[gh-bandit-guard]/entities/[-3]";
		JsonObject update = edit(RECORDED, "characters/[gh-brute]/health=12", "elementBoard/[fire]/state='strong'");
		JsonObject current = edit(RECORDED, guard + "/health=4", "characters/[gh-tinkerer]/experience=1");
		JsonObject merged = merges(RECORDED, update, current, "value:gh-brute/health", "element:fire");
		assertThat(merged)
				.isEqualTo(edit(current, "characters/[gh-brute]/health=12", "elementBoard/[fire]/state='strong'"));
		// fields the server's model doesn't have are still there
		assertThat(at(merged, "characters/[gh-brute]/initiativeVisible").getAsBoolean()).isTrue();
		assertThat(at(merged, "characters/[gh-brute]/fullView")).isNotNull();
	}

	@Test
	void recordedGameRejectsCrossingEditsToTheSameGroup() {
		String guard = "monsters/[gh-bandit-guard]/entities/[-3]";
		rejects(RECORDED, edit(RECORDED, guard + "/health=4"), edit(RECORDED, guard + "/health=5"),
				"value:gh-bandit-guard/-3/health");
		// ending the brute's turn while another player ends the round
		rejects(RECORDED,
				edit(RECORDED, "characters/[gh-brute]/active=false", "characters/[gh-spellweaver]/active=true"),
				edit(RECORDED, "state='draw'", "round=2"), "turn");
	}

	@Test
	void everyPathOfTheRecordedGameHasAGroup() {
		List<Change> changes = new ArrayList<>(JsonDiff.diff(new JsonObject(), RECORDED, CollisionGroups.BOOKKEEPING));
		// and every field inside the entries, not only the entries
		for (String list : List.of("characters", "monsters", "elementBoard", "entitiesCounter", "parties")) {
			JsonObject withoutEntries = RECORDED.deepCopy();
			withoutEntries.getAsJsonArray(list).asList().forEach(entry -> {
				if (entry.isJsonObject()) {
					entry.getAsJsonObject().keySet().stream().filter(key -> !Set.of("name", "edition", "number",
							"type", "identifier", "id", "uuid").contains(key)).toList()
							.forEach(entry.getAsJsonObject()::remove);
				}
			});
			changes.addAll(JsonDiff.diff(withoutEntries, RECORDED, CollisionGroups.BOOKKEEPING));
		}
		assertThat(changes).hasSizeGreaterThan(100);
		List<String> groups = changes.stream()
				.map(change -> CollisionGroups.groupOf(change, new JsonObject(), RECORDED).group()).distinct()
				.toList();
		assertThat(groups).contains("turn", "presence:gh-brute", "presence:gh-bandit-guard", "value:gh-brute/health",
				"value:gh-brute/progress", "presence:gh-bandit-guard/-1", "deck:gh-brute-am",
				"deck:gh-bandit-guard-ability", "deck:monster-am", "deck:loot", "element:fire",
				"counter:monster/gh-bandit-guard", "scenario", "value:party/level", "value:game/gameClock");
	}

}
