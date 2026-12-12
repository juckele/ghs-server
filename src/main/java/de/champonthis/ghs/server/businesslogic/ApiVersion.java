package de.champonthis.ghs.server.businesslogic;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import de.champonthis.ghs.server.util.SemanticVersion;

/**
 * API versions of the client protocol. The server states its own version and
 * refuses clients below {@code ghs-server.minApiVersion} (default
 * {@code 0.0.0}). Clients send their version as {@code "api"} in websocket
 * messages and as {@code X-GHS-API} header in REST requests, a missing or
 * invalid version counts as {@code 0.0.0}.
 */
@Component
public class ApiVersion {

	/**
	 * API version of this server, raise it with every change of the protocol to
	 * the version of the release that ships the change, so every API version
	 * names a release
	 */
	public static final String API_VERSION = "1.4.0";

	public static final String HEADER = "X-GHS-API";
	public static final String MIN_HEADER = "X-GHS-Min-API";

	public static final String UPGRADE_REQUIRED = "upgrade-required";
	// clients before API versions show the text of any error raw, keep it unchanged
	public static final String UPGRADE_MESSAGE = "This server needs a newer version of Gloomhaven Secretariat. Update the app, then connect again.";

	private final SemanticVersion minApiVersion;

	public ApiVersion(@Value("${ghs-server.minApiVersion:0.0.0}") String minApiVersion) {
		try {
			this.minApiVersion = SemanticVersion.parse(minApiVersion);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("ghs-server.minApiVersion must be a version like 1.4.0, not '"
					+ minApiVersion + "'", e);
		}
	}

	/** the minimum as MAJOR.MINOR.PATCH */
	public String getMinApiVersion() {
		return minApiVersion.toString();
	}

	public boolean supported(SemanticVersion clientVersion) {
		return clientVersion.compareTo(minApiVersion) >= 0;
	}

	/** version of a websocket message's {@code "api"} value, only strings count */
	public static SemanticVersion clientVersion(JsonElement api) {
		if (api == null || !api.isJsonPrimitive() || !api.getAsJsonPrimitive().isString()) {
			return SemanticVersion.ZERO;
		}
		return SemanticVersion.parseOrZero(api.getAsString());
	}

	/** version of a REST request's {@code X-GHS-API} header */
	public static SemanticVersion clientVersion(String header) {
		return SemanticVersion.parseOrZero(header);
	}

	/** fields of the refusal, for websocket and REST */
	public JsonObject upgradeRequired() {
		JsonObject error = new JsonObject();
		error.addProperty("reason", UPGRADE_REQUIRED);
		error.addProperty("apiVersion", API_VERSION);
		error.addProperty("minApiVersion", getMinApiVersion());
		error.addProperty("message", UPGRADE_MESSAGE);
		return error;
	}

}
