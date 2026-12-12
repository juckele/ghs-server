package de.champonthis.ghs.server.socket.model;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.champonthis.ghs.server.businesslogic.Manager;

/**
 * What a client built an update on, its {@code builtOn} field: {@code "rev 9"}, the server revision 9 the client
 * applied, or {@code "seq 2"}, the client's own update 2.
 */
public record BuiltOn(Kind kind, long number) {

	public enum Kind {
		REV, SEQ
	}

	private static final Pattern FORMAT = Pattern.compile("(rev|seq) (-?\\d{1,19})");

	/**
	 * Parses {@code "rev N"} or {@code "seq N"}, throws an {@link IllegalArgumentException} for anything else.
	 */
	public static BuiltOn parse(String value) {
		Matcher matcher = value != null ? FORMAT.matcher(value) : null;
		if (matcher == null || !matcher.matches()) {
			throw new IllegalArgumentException("invalid 'builtOn'");
		}
		long number;
		try {
			number = Long.parseLong(matcher.group(2));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("invalid 'builtOn'");
		}
		Kind kind = matcher.group(1).equals("rev") ? Kind.REV : Kind.SEQ;
		// revisions are valid up to MAX_REVISION and start at -1 for new games, seqs count from 1
		if (kind == Kind.REV ? !Manager.validRevision(number) : !SyncFields.validSeq(number)) {
			throw new IllegalArgumentException("invalid 'builtOn'");
		}
		return new BuiltOn(kind, number);
	}

	@Override
	public String toString() {
		return kind.name().toLowerCase(Locale.ROOT) + " " + number;
	}

}
