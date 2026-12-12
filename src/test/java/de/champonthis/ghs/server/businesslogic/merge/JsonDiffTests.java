package de.champonthis.ghs.server.businesslogic.merge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

class JsonDiffTests {

	// JSON with single quotes, for readability
	static JsonObject json(String json) {
		return JsonParser.parseString(json.replace('\'', '"')).getAsJsonObject();
	}

	private static List<String> diff(String base, String other) {
		return JsonDiff.diff(json(base), json(other), Set.of()).stream().map(Change::toString).toList();
	}

	private static final String GUARD = "{'edition':'gh','name':'bandit-guard','entities':[%s]}";

	private static String standee(int number, int health) {
		return "{'number':" + number + ",'health':" + health + "}";
	}

	@Test
	void equalStatesHaveNoChanges() {
		assertThat(diff("{'round':1,'characters':[{'edition':'gh','name':'brute','health':8}]}",
				"{'round':1,'characters':[{'edition':'gh','name':'brute','health':8}]}")).isEmpty();
	}

	@Test
	void valuesAreDiffedFieldByField() {
		assertThat(diff("{'round':1,'scenario':{'index':'1','edition':'gh'}}",
				"{'round':2,'scenario':{'index':'2','edition':'gh'}}"))
				.containsExactly("changed round", "changed scenario/index");
	}

	@Test
	void charactersAreMatchedByEditionAndName() {
		assertThat(diff(
				"{'characters':[{'edition':'gh','name':'brute','health':8},{'edition':'gh','name':'tinkerer','health':6}]}",
				"{'characters':[{'edition':'gh','name':'tinkerer','health':5},{'edition':'gh','name':'brute','health':8}]}"))
				.containsExactly("changed characters/[gh-tinkerer]/health");
	}

	@Test
	void figureOrderIsAChangeOnlyForFiguresInBoth() {
		assertThat(diff("{'figures':['gh-brute','gh-tinkerer','gh-bandit-guard']}",
				"{'figures':['gh-tinkerer','gh-brute','gh-bandit-guard']}")).containsExactly("reordered figures");
		// an addition or removal doesn't change the relative order of the others
		assertThat(diff("{'figures':['gh-brute','gh-tinkerer','gh-bandit-guard']}",
				"{'figures':['gh-living-bones','gh-brute','gh-bandit-guard']}"))
				.containsExactly("removed figures/[gh-tinkerer]", "added figures/[gh-living-bones]");
		assertThat(diff("{'figures':['gh-brute','gh-tinkerer']}", "{'figures':['gh-tinkerer','gh-brute','gh-x']}"))
				.containsExactly("reordered figures", "added figures/[gh-x]");
	}

	@Test
	void standeesAreMatchedByNumberAndTheirOrderIsNotAChange() {
		String base = "{'monsters':[" + GUARD.formatted(standee(1, 5) + "," + standee(2, 5) + "," + standee(3, 5))
				+ "]}";
		String reordered = "{'monsters':["
				+ GUARD.formatted(standee(3, 5) + "," + standee(1, 5) + "," + standee(2, 4)) + "]}";
		assertThat(diff(base, reordered)).containsExactly("changed monsters/[gh-bandit-guard]/entities/[2]/health");
	}

	@Test
	void standeesAddedAndRemoved() {
		String base = "{'monsters':[" + GUARD.formatted(standee(1, 5) + "," + standee(2, 5)) + "]}";
		String other = "{'monsters':[" + GUARD.formatted(standee(2, 5) + "," + standee(4, 5)) + "]}";
		assertThat(diff(base, other)).containsExactly("removed monsters/[gh-bandit-guard]/entities/[1]",
				"added monsters/[gh-bandit-guard]/entities/[4]");
	}

	@Test
	void anAddedOrRemovedEntryIsOneChange() {
		assertThat(diff("{'monsters':[]}", "{'monsters':[" + GUARD.formatted(standee(1, 5)) + "]}"))
				.containsExactly("added monsters/[gh-bandit-guard]");
		assertThat(diff("{'monsters':[" + GUARD.formatted(standee(1, 5)) + "]}", "{}"))
				.containsExactly("removed monsters/[gh-bandit-guard]");
	}

	@Test
	void summonsAndObjectiveContainersAreMatchedByUuid() {
		assertThat(diff(
				"{'characters':[{'edition':'gh','name':'mindthief','summons':[{'uuid':'a','name':'rat','health':2},{'uuid':'b','name':'rat','health':2}]}]}",
				"{'characters':[{'edition':'gh','name':'mindthief','summons':[{'uuid':'b','name':'rat','health':1},{'uuid':'a','name':'rat','health':2}]}]}"))
				.containsExactly("changed characters/[gh-mindthief]/summons/[b]/health");
		assertThat(diff("{'objectiveContainers':[{'uuid':'u1','health':3},{'uuid':'u2','health':3}]}",
				"{'objectiveContainers':[{'uuid':'u2','health':3},{'uuid':'u1','health':2}]}"))
				.containsExactly("changed objectiveContainers/[u1]/health");
	}

	@Test
	void objectiveContainersAreNamedLikeInFigures() {
		List<Change> changes = JsonDiff.diff(json("{'objectiveContainers':[{'uuid':'u1','escort':true,'health':3}]}"),
				json("{'objectiveContainers':[{'uuid':'u1','escort':true,'health':2}]}"), Set.of());
		JsonPath.Entry entry = (JsonPath.Entry) changes.get(0).path().segments().get(1);
		assertThat(entry.key()).isEqualTo("u1");
		assertThat(entry.name()).isEqualTo("escort-u1");
	}

	@Test
	void conditionsAreMatchedByName() {
		String base = "{'characters':[{'edition':'gh','name':'brute','entityConditions':[{'name':'poison','value':1},{'name':'wound','value':1}]}]}";
		String other = "{'characters':[{'edition':'gh','name':'brute','entityConditions':[{'name':'wound','value':1,'state':'expire'},{'name':'muddle','value':1}]}]}";
		assertThat(diff(base, other)).containsExactly("removed characters/[gh-brute]/entityConditions/[poison]",
				"changed characters/[gh-brute]/entityConditions/[wound]/state",
				"added characters/[gh-brute]/entityConditions/[muddle]");
	}

	@Test
	void elementsCountersAndPartiesAreMatchedByIdentity() {
		assertThat(diff("{'elementBoard':[{'type':'fire','state':'inert'},{'type':'ice','state':'inert'}]}",
				"{'elementBoard':[{'type':'ice','state':'strong'},{'type':'fire','state':'inert'}]}"))
				.containsExactly("changed elementBoard/[ice]/state");
		assertThat(diff(
				"{'entitiesCounter':[{'identifier':{'name':'bandit-guard','edition':'gh','type':'monster','marker':'','tags':[]},'total':2,'killed':0}]}",
				"{'entitiesCounter':[{'identifier':{'name':'bandit-guard','edition':'gh','type':'monster','marker':'','tags':[]},'total':2,'killed':1}]}"))
				.containsExactly("changed entitiesCounter/[monster/gh-bandit-guard]/killed");
		assertThat(diff("{'parties':[{'id':0,'name':'a'},{'id':1,'name':'b'}]}",
				"{'parties':[{'id':1,'name':'c'},{'id':0,'name':'a'}]}"))
				.containsExactly("changed parties/[1]/name");
	}

	@Test
	void otherListsAreComparedWhole() {
		assertThat(diff("{'characters':[{'edition':'gh','name':'brute','immunities':['poison','wound']}]}",
				"{'characters':[{'edition':'gh','name':'brute','immunities':['wound','poison']}]}"))
				.containsExactly("changed characters/[gh-brute]/immunities");
		assertThat(diff("{'monsterAttackModifierDeck':{'current':1,'cards':['plus1','minus1']}}",
				"{'monsterAttackModifierDeck':{'current':1,'cards':['minus1','plus1']}}"))
				.containsExactly("changed monsterAttackModifierDeck/cards");
	}

	@Test
	void aListWithoutIdentitiesIsComparedWhole() {
		// two standees numbered 1: they can't be told apart
		assertThat(diff("{'monsters':[" + GUARD.formatted(standee(1, 5) + "," + standee(1, 5)) + "]}",
				"{'monsters':[" + GUARD.formatted(standee(1, 5) + "," + standee(1, 4)) + "]}"))
				.containsExactly("changed monsters/[gh-bandit-guard]/entities");
		// summons without a uuid
		assertThat(diff("{'characters':[{'edition':'gh','name':'mindthief','summons':[{'name':'rat'}]}]}",
				"{'characters':[{'edition':'gh','name':'mindthief','summons':[]}]}"))
				.containsExactly("changed characters/[gh-mindthief]/summons");
	}

	@Test
	void unknownFieldsAreDiffed() {
		assertThat(diff("{'futureField':{'a':1},'characters':[{'edition':'gh','name':'brute','initiativeVisible':false}]}",
				"{'futureField':{'a':2},'characters':[{'edition':'gh','name':'brute','initiativeVisible':true}]}"))
				.containsExactly("changed futureField/a", "changed characters/[gh-brute]/initiativeVisible");
	}

	@Test
	void missingNullAndEmptyAreTheSame() {
		assertThat(diff("{'finish':null,'objectiveContainers':[]}", "{'finish':{}}")).isEmpty();
		assertThat(diff("{}", "{'finish':{'success':true}}")).containsExactly("changed finish/success");
		assertThat(diff("{}", "{'objectiveContainers':[{'uuid':'u1'}]}"))
				.containsExactly("added objectiveContainers/[u1]");
		// a list not matched by identity is a value: empty and missing differ
		assertThat(diff("{}", "{'roundResets':[]}")).containsExactly("changed roundResets");
	}

	@Test
	void ignoredRootFieldsAreNotDiffed() {
		assertThat(JsonDiff.diff(json("{'revision':1,'playSeconds':10,'round':1,'scenario':{'revision':1}}"),
				json("{'revision':2,'playSeconds':20,'round':1,'scenario':{'revision':2}}"),
				Set.of("revision", "playSeconds")).stream().map(Change::toString))
				.containsExactly("changed scenario/revision");
	}

}
