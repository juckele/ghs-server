package de.champonthis.ghs.server.businesslogic.merge;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class JsonPathTests {

	@Test
	void parsesFieldsAndEntryKeys() {
		JsonPath path = JsonPath.parse("entitiesCounter/[monster/gh-bandit-guard]/killed");
		assertThat(path.segments()).containsExactly(new JsonPath.Field("entitiesCounter"),
				new JsonPath.Entry("monster/gh-bandit-guard", "monster/gh-bandit-guard"),
				new JsonPath.Field("killed"));
		assertThat(path).hasToString("entitiesCounter/[monster/gh-bandit-guard]/killed");
		assertThat(JsonPath.parse("")).isEqualTo(JsonPath.ROOT);
	}

	@Test
	void entriesAreTheSameByKey() {
		assertThat(new JsonPath.Entry("u1", "objective-u1")).isEqualTo(new JsonPath.Entry("u1", "escort-u1"));
		assertThat(JsonPath.parse("objectiveContainers/[u1]/health")
				.startsWith(JsonPath.ROOT.field("objectiveContainers").entry("u1", "objective-u1"))).isTrue();
		assertThat(JsonPath.parse("monsters/[gh-a]/entities/[10]")
				.startsWith(JsonPath.parse("monsters/[gh-a]/entities/[1]"))).isFalse();
	}

}
