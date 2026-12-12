package de.champonthis.ghs.server.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SemanticVersionTests {

	private static SemanticVersion v(String version) {
		return SemanticVersion.parse(version);
	}

	@Test
	void comparesMajorMinorPatchNumerically() {
		assertThat(v("1.4.0")).isLessThan(v("1.5.0"));
		assertThat(v("1.5.0")).isLessThan(v("1.10.0"));
		assertThat(v("1.9.9")).isLessThan(v("2.0.0"));
		assertThat(v("1.4.2")).isLessThan(v("1.4.10"));
		assertThat(v("0.0.0")).isLessThan(v("0.0.1"));
		assertThat(v("1.4.0")).isEqualByComparingTo(v("1.4.0"));
		assertThat(v("2.0.0")).isGreaterThan(v("1.99.99"));
	}

	@Test
	void acceptsLeadingV() {
		assertThat(v("v1.4.0")).isEqualTo(new SemanticVersion(1, 4, 0));
		assertThat(v("V1.4.0")).isEqualTo(new SemanticVersion(1, 4, 0));
		assertThat(v(" v1.4.0 ")).isEqualTo(new SemanticVersion(1, 4, 0));
	}

	@Test
	void fillsMissingParts() {
		assertThat(v("1.5")).isEqualTo(new SemanticVersion(1, 5, 0));
		assertThat(v("2")).isEqualTo(new SemanticVersion(2, 0, 0));
		assertThat(v("v1")).isEqualTo(new SemanticVersion(1, 0, 0));
	}

	@Test
	void ignoresPreReleaseAndBuildSuffix() {
		assertThat(v("1.4.0-beta.2")).isEqualTo(new SemanticVersion(1, 4, 0));
		assertThat(v("1.4.0+build.7")).isEqualTo(new SemanticVersion(1, 4, 0));
		assertThat(v("v1.5-rc1+abc")).isEqualTo(new SemanticVersion(1, 5, 0));
		assertThat(v("1.4.0-SNAPSHOT")).isEqualByComparingTo(v("1.4.0"));
	}

	@Test
	void rejectsGarbage() {
		for (String garbage : new String[] { null, "", " ", "v", "abc", "1.", "1..0", ".1", "1.4.0.1", "1.4.x",
				"-1.0.0", "1.4.0beta", "vv1.0", "99999999999.0.0" }) {
			assertThatThrownBy(() -> SemanticVersion.parse(garbage)).as(String.valueOf(garbage))
					.isInstanceOf(IllegalArgumentException.class);
			assertThat(SemanticVersion.parseOrZero(garbage)).isEqualTo(SemanticVersion.ZERO);
		}
	}

	@Test
	void printsMajorMinorPatch() {
		assertThat(v("v1.5-beta").toString()).isEqualTo("1.5.0");
		assertThat(SemanticVersion.ZERO.toString()).isEqualTo("0.0.0");
	}

}
