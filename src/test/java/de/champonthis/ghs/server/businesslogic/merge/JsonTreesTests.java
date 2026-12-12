package de.champonthis.ghs.server.businesslogic.merge;

import static de.champonthis.ghs.server.businesslogic.merge.JsonDiffTests.json;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

class JsonTreesTests {

	private static final String TREE = "{'figures':['gh-a','gh-b','gh-c'],'monsters':[{'edition':'gh','name':'a','entities':[{'number':1,'health':5}]}]}";

	@Test
	void getFindsEntriesByIdentity() {
		JsonObject tree = json(TREE);
		assertThat(JsonTrees.get(tree, JsonPath.parse("monsters/[gh-a]/entities/[1]/health")).getAsInt())
				.isEqualTo(5);
		assertThat(JsonTrees.get(tree, JsonPath.parse("monsters/[gh-a]/entities/[2]/health"))).isNull();
		assertThat(JsonTrees.get(tree, JsonPath.parse("figures/[gh-b]")).getAsString()).isEqualTo("gh-b");
	}

	@Test
	void setReplacesRemovesAndCreates() {
		JsonObject tree = json(TREE);
		assertThat(JsonTrees.set(tree, JsonPath.parse("monsters/[gh-a]/entities/[1]/health"), new JsonPrimitive(3),
				null)).isTrue();
		assertThat(JsonTrees.set(tree, JsonPath.parse("party/loot/lumber"), new JsonPrimitive(2), null)).isTrue();
		assertThat(JsonTrees.set(tree, JsonPath.parse("figures/[gh-b]"), null, null)).isTrue();
		assertThat(tree).isEqualTo(json(
				"{'figures':['gh-a','gh-c'],'monsters':[{'edition':'gh','name':'a','entities':[{'number':1,'health':3}]}],'party':{'loot':{'lumber':2}}}"));
	}

	@Test
	void setUnderAMissingEntryDoesNothing() {
		JsonObject tree = json(TREE);
		assertThat(JsonTrees.set(tree, JsonPath.parse("monsters/[gh-a]/entities/[2]/health"), new JsonPrimitive(3),
				null)).isFalse();
		assertThat(tree).isEqualTo(json(TREE));
	}

	@Test
	void newEntriesGoNextToTheirNeighboursInTheGivenOrder() {
		JsonObject tree = json(TREE);
		JsonTrees.set(tree, JsonPath.parse("figures/[gh-x]"), new JsonPrimitive("gh-x"),
				json("{'l':['gh-a','gh-x','gh-c']}").get("l"));
		// no neighbour before it: before the one after it
		JsonTrees.set(tree, JsonPath.parse("figures/[gh-y]"), new JsonPrimitive("gh-y"),
				json("{'l':['gh-y','gh-c']}").get("l"));
		// no neighbour at all: last
		JsonTrees.set(tree, JsonPath.parse("figures/[gh-z]"), new JsonPrimitive("gh-z"), null);
		assertThat(tree.get("figures")).isEqualTo(json("{'l':['gh-a','gh-x','gh-b','gh-y','gh-c','gh-z']}").get("l"));
	}

}
