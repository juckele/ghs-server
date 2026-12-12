package de.champonthis.ghs.server.socket.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import de.champonthis.ghs.server.businesslogic.Manager;

class SyncFieldsTests {

	private static SyncFields parse(String json) {
		return SyncFields.parse(JsonParser.parseString(json).getAsJsonObject());
	}

	private static void assertInvalid(String json, String error) {
		assertThatThrownBy(() -> parse(json)).isInstanceOf(IllegalArgumentException.class).hasMessage(error);
	}

	@Test
	void messageWithoutFieldsHasNone() {
		SyncFields fields = parse("{\"type\":\"game\",\"code\":\"x\",\"payload\":{}}");
		assertThat(fields.client()).isNull();
		assertThat(fields.seq()).isNull();
		assertThat(fields.builtOn()).isNull();
	}

	@Test
	void nullFieldsCountAsAbsent() {
		assertThat(parse("{\"client\":null,\"seq\":null,\"builtOn\":null}"))
				.isEqualTo(new SyncFields(null, null, null));
	}

	@Test
	void allFieldsAreRead() {
		SyncFields fields = parse("{\"type\":\"game\",\"client\":\"device-1\",\"seq\":3,\"builtOn\":\"rev 9\"}");
		assertThat(fields.client()).isEqualTo("device-1");
		assertThat(fields.seq()).isEqualTo(3L);
		assertThat(fields.builtOn()).isEqualTo(new BuiltOn(BuiltOn.Kind.REV, 9));
	}

	@Test
	void builtOnNamesARevisionOrAnOwnUpdate() {
		assertThat(BuiltOn.parse("rev 9")).isEqualTo(new BuiltOn(BuiltOn.Kind.REV, 9));
		assertThat(BuiltOn.parse("seq 2")).isEqualTo(new BuiltOn(BuiltOn.Kind.SEQ, 2));
		// new games start at revision -1
		assertThat(BuiltOn.parse("rev -1")).isEqualTo(new BuiltOn(BuiltOn.Kind.REV, -1));
		assertThat(BuiltOn.parse("rev 0").toString()).isEqualTo("rev 0");
		assertThat(BuiltOn.parse("seq 12").toString()).isEqualTo("seq 12");
	}

	@Test
	void clientAloneIsRead() {
		// request-game names the client, without a seq
		SyncFields fields = parse("{\"type\":\"request-game\",\"client\":\"device-1\"}");
		assertThat(fields).isEqualTo(new SyncFields("device-1", null, null));
	}

	@Test
	void invalidClientIsRejected() {
		assertInvalid("{\"client\":\"\"}", "invalid 'client'");
		assertInvalid("{\"client\":7}", "invalid 'client'");
		assertInvalid("{\"client\":{}}", "invalid 'client'");
		JsonObject message = new JsonObject();
		message.addProperty("client", "x".repeat(SyncFields.MAX_CLIENT_LENGTH + 1));
		assertThatThrownBy(() -> SyncFields.parse(message)).hasMessage("'client' too long!");
		message.addProperty("client", "x".repeat(SyncFields.MAX_CLIENT_LENGTH));
		assertThat(SyncFields.parse(message).client()).hasSize(SyncFields.MAX_CLIENT_LENGTH);
	}

	@Test
	void invalidSeqIsRejected() {
		assertInvalid("{\"client\":\"c\",\"seq\":0}", "invalid 'seq'");
		assertInvalid("{\"client\":\"c\",\"seq\":-1}", "invalid 'seq'");
		assertInvalid("{\"client\":\"c\",\"seq\":1.5}", "invalid 'seq'");
		assertInvalid("{\"client\":\"c\",\"seq\":\"3\"}", "invalid 'seq'");
		assertInvalid("{\"client\":\"c\",\"seq\":true}", "invalid 'seq'");
		assertInvalid("{\"client\":\"c\",\"seq\":1e400}", "invalid 'seq'");
		assertInvalid("{\"client\":\"c\",\"seq\":" + (Manager.MAX_REVISION + 1) + "}", "invalid 'seq'");
		assertThat(parse("{\"client\":\"c\",\"seq\":" + Manager.MAX_REVISION + "}").seq())
				.isEqualTo(Manager.MAX_REVISION);
		assertThat(parse("{\"client\":\"c\",\"seq\":4.0}").seq()).isEqualTo(4L);
	}

	@Test
	void seqNeedsAClient() {
		assertInvalid("{\"seq\":1}", "'client' missing");
	}

	@Test
	void invalidBuiltOnIsRejected() {
		assertInvalid("{\"builtOn\":\"rev\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"rev9\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"rev  9\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"REV 9\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"base 9\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"rev 9.5\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"seq 0\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"seq -2\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"rev " + (Manager.MAX_REVISION + 1) + "\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":\"rev 99999999999999999999\"}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":9}", "invalid 'builtOn'");
		assertInvalid("{\"builtOn\":{\"rev\":9}}", "invalid 'builtOn'");
	}

}
