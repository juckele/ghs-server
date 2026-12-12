package de.champonthis.ghs.server.businesslogic.merge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

class PathPatternTests {

	@Test
	void bindsEntriesAndFields() {
		PathPattern.Match match = PathPattern.of("monsters/{figure}/entities/{entity}/<field>")
				.match(JsonPath.parse("monsters/[gh-bandit-guard]/entities/[3]/health")).orElseThrow();
		assertThat(match.bindings()).isEqualTo(Map.of("figure", "gh-bandit-guard", "entity", "3", "field", "health"));
		assertThat(match.length()).isEqualTo(5);
	}

	@Test
	void restMatchesFurtherFieldsButNoEntries() {
		PathPattern pattern = PathPattern.of("characters/{figure}/<field>/**");
		assertThat(pattern.match(JsonPath.parse("characters/[gh-brute]/progress/gold")).orElseThrow().length())
				.isEqualTo(3);
		assertThat(pattern.matches(JsonPath.parse("characters/[gh-brute]/health"))).isTrue();
		assertThat(pattern.matches(JsonPath.parse("characters/[gh-brute]/summons/[u1]/health"))).isFalse();
		assertThat(pattern.matches(JsonPath.parse("characters/[gh-brute]"))).isFalse();
	}

	@Test
	void withoutRestThePathMustEnd() {
		assertThat(PathPattern.of("figures").matches(JsonPath.parse("figures"))).isTrue();
		assertThat(PathPattern.of("figures").matches(JsonPath.parse("figures/[gh-brute]"))).isFalse();
		assertThat(PathPattern.of("figures/{figure}").matches(JsonPath.parse("figures"))).isFalse();
	}

}
