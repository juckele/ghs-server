package de.champonthis.ghs.server.socket.model;

import java.math.BigDecimal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import de.champonthis.ghs.server.businesslogic.Manager;

/**
 * The fields beside {@code type} that name what an update was built on, each {@code null} when absent. Clients
 * without multi-user sync send none of them.
 *
 * @param client  an id for the client's device, kept across reconnects
 * @param seq     the update's number from this client, counting from 1
 * @param builtOn the server revision or own update the update was built on
 */
public record SyncFields(String client, Long seq, BuiltOn builtOn) {

	public static final int MAX_CLIENT_LENGTH = 1024;

	/**
	 * Reads the fields of a message, throws an {@link IllegalArgumentException} with the error for the client if
	 * one is invalid.
	 */
	public static SyncFields parse(JsonObject message) {
		String client = null;
		JsonElement clientElement = message.get("client");
		if (clientElement != null && !clientElement.isJsonNull()) {
			if (!isString(clientElement) || clientElement.getAsString().isEmpty()) {
				throw new IllegalArgumentException("invalid 'client'");
			}
			client = clientElement.getAsString();
			if (client.length() > MAX_CLIENT_LENGTH) {
				throw new IllegalArgumentException("'client' too long!");
			}
		}

		Long seq = null;
		JsonElement seqElement = message.get("seq");
		if (seqElement != null && !seqElement.isJsonNull()) {
			seq = parseSeq(seqElement);
			// a seq is counted per client
			if (client == null) {
				throw new IllegalArgumentException("'client' missing");
			}
		}

		BuiltOn builtOn = null;
		JsonElement builtOnElement = message.get("builtOn");
		if (builtOnElement != null && !builtOnElement.isJsonNull()) {
			if (!isString(builtOnElement)) {
				throw new IllegalArgumentException("invalid 'builtOn'");
			}
			builtOn = BuiltOn.parse(builtOnElement.getAsString());
		}

		return new SyncFields(client, seq, builtOn);
	}

	// seqs are javascript numbers on the client, they are limited like revisions
	public static boolean validSeq(long seq) {
		return seq >= 1 && seq <= Manager.MAX_REVISION;
	}

	private static long parseSeq(JsonElement element) {
		if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
			try {
				long seq = new BigDecimal(element.getAsString()).longValueExact();
				if (validSeq(seq)) {
					return seq;
				}
			} catch (ArithmeticException | NumberFormatException e) {
				// not an integer, or out of range
			}
		}
		throw new IllegalArgumentException("invalid 'seq'");
	}

	private static boolean isString(JsonElement element) {
		return element.isJsonPrimitive() && ((JsonPrimitive) element).isString();
	}

}
