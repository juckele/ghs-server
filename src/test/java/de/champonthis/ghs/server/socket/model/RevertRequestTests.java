package de.champonthis.ghs.server.socket.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonParser;

import de.champonthis.ghs.server.businesslogic.Manager;

class RevertRequestTests {

	private static RevertRequest parse(String json) {
		return RevertRequest.parse(JsonParser.parseString(json).getAsJsonObject());
	}

	private static void assertInvalid(String json, String error) {
		assertThatThrownBy(() -> parse(json)).isInstanceOf(IllegalArgumentException.class).hasMessage(error);
	}

	@Test
	void anUndoWithoutRevertIsNone() {
		assertThat(parse("{\"type\":\"game-undo\",\"payload\":{}}")).isNull();
		assertThat(parse("{\"revert\":null}")).isNull();
	}

	@Test
	void oneRevisionOrSeveralNewestFirst() {
		assertThat(parse("{\"revert\":42}").revisions()).containsExactly(42L);
		assertThat(parse("{\"revert\":[42]}").revisions()).containsExactly(42L);
		assertThat(parse("{\"revert\":[41,44,43,44]}").revisions())
				.as("sorted newest first, without repeats").containsExactly(44L, 43L, 41L);
		assertThat(parse("{\"revert\":42}").snapshots()).isEmpty();
	}

	@Test
	void snapshotsAreReadByRevision() {
		RevertRequest request = parse("{\"revert\":[43,42],\"snapshots\":["
				+ "{\"revision\":42,\"before\":{\"revision\":41},\"after\":{\"revision\":42}}]}");
		assertThat(request.snapshots()).containsOnlyKeys(42L);
		assertThat(request.snapshots().get(42L).before().get("revision").getAsLong()).isEqualTo(41);
		assertThat(request.snapshots().get(42L).after().get("revision").getAsLong()).isEqualTo(42);
	}

	@Test
	void invalidFieldsAreErrors() {
		assertInvalid("{\"revert\":\"42\"}", "invalid 'revert'");
		assertInvalid("{\"revert\":[]}", "invalid 'revert'");
		assertInvalid("{\"revert\":[42,\"x\"]}", "invalid 'revert'");
		assertInvalid("{\"revert\":4.5}", "invalid 'revert'");
		assertInvalid("{\"revert\":" + (Manager.MAX_REVISION + 1) + "}", "invalid 'revert'");
		assertInvalid("{\"revert\":{}}", "invalid 'revert'");
		assertInvalid("{\"revert\":42,\"snapshots\":{}}", "invalid 'snapshots'");
		assertInvalid("{\"revert\":42,\"snapshots\":[{\"revision\":42,\"before\":{}}]}", "invalid 'snapshots'");
		assertInvalid("{\"revert\":42,\"snapshots\":[{\"before\":{},\"after\":{}}]}", "invalid 'snapshots'");
		assertInvalid("{\"revert\":42,\"snapshots\":[{\"revision\":\"42\",\"before\":{},\"after\":{}}]}",
				"invalid 'snapshots'");
	}

	@Test
	void theNumberOfRevisionsIsLimited() {
		StringBuilder json = new StringBuilder("{\"revert\":[");
		for (int revision = 1; revision <= RevertRequest.MAX_REVISIONS + 1; revision++) {
			json.append(revision > 1 ? "," : "").append(revision);
		}
		assertInvalid(json.append("]}").toString(), "invalid 'revert'");
	}

}
