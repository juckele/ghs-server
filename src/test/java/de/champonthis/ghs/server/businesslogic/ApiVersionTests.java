package de.champonthis.ghs.server.businesslogic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import de.champonthis.ghs.server.util.SemanticVersion;

class ApiVersionTests {

	@Test
	void messageVersionCountsAsZeroUnlessVersionString() {
		assertThat(ApiVersion.clientVersion((JsonElement) null)).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion(JsonNull.INSTANCE)).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion(new JsonPrimitive(2))).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion(new JsonPrimitive(true))).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion(new JsonObject())).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion(new JsonPrimitive("abc"))).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion(new JsonPrimitive("v1.5"))).isEqualTo(new SemanticVersion(1, 5, 0));
	}

	@Test
	void headerVersionCountsAsZeroUnlessVersion() {
		assertThat(ApiVersion.clientVersion((String) null)).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion("two")).isEqualTo(SemanticVersion.ZERO);
		assertThat(ApiVersion.clientVersion("1.10.0")).isEqualTo(new SemanticVersion(1, 10, 0));
	}

	@Test
	void refusesBelowTheMinimum() {
		assertThat(new ApiVersion("0.0.0").supported(SemanticVersion.ZERO)).isTrue();
		ApiVersion apiVersion = new ApiVersion("1.5.0");
		assertThat(apiVersion.supported(SemanticVersion.ZERO)).isFalse();
		assertThat(apiVersion.supported(SemanticVersion.parse("1.4.0"))).isFalse();
		assertThat(apiVersion.supported(SemanticVersion.parse("1.5.0"))).isTrue();
		assertThat(apiVersion.supported(SemanticVersion.parse("1.10.0"))).isTrue();
	}

	@Test
	void normalizesTheMinimum() {
		assertThat(new ApiVersion("v1.5").getMinApiVersion()).isEqualTo("1.5.0");
	}

	@Test
	void invalidMinimumFails() {
		assertThatThrownBy(() -> new ApiVersion("latest")).isInstanceOf(IllegalArgumentException.class)
				.hasMessage("ghs-server.minApiVersion must be a version like 1.4.0, not 'latest'");
	}

}
