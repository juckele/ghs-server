package de.champonthis.ghs.server.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.EqualsAndHashCode;
import lombok.Getter;

/**
 * A MAJOR.MINOR.PATCH version like {@code build.version}. Parsing accepts a
 * leading {@code v} and missing parts ({@code 1.5} is {@code 1.5.0}) and
 * ignores a pre-release or build suffix after {@code -} or {@code +}.
 */
@Getter
@EqualsAndHashCode
public class SemanticVersion implements Comparable<SemanticVersion> {

	public static final SemanticVersion ZERO = new SemanticVersion(0, 0, 0);

	private static final Pattern PATTERN = Pattern.compile("[vV]?(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:[-+].*)?");

	private final int major;
	private final int minor;
	private final int patch;

	public SemanticVersion(int major, int minor, int patch) {
		this.major = major;
		this.minor = minor;
		this.patch = patch;
	}

	/**
	 * @throws IllegalArgumentException for anything but a version
	 */
	public static SemanticVersion parse(String version) {
		Matcher matcher = version != null ? PATTERN.matcher(version.trim()) : null;
		if (matcher == null || !matcher.matches()) {
			throw new IllegalArgumentException("invalid version '" + version + "'");
		}
		try {
			return new SemanticVersion(part(matcher.group(1)), part(matcher.group(2)), part(matcher.group(3)));
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("invalid version '" + version + "'", e);
		}
	}

	/** the version, or {@link #ZERO} for anything but a version */
	public static SemanticVersion parseOrZero(String version) {
		try {
			return parse(version);
		} catch (IllegalArgumentException e) {
			return ZERO;
		}
	}

	private static int part(String part) {
		return part != null ? Integer.parseInt(part) : 0;
	}

	@Override
	public int compareTo(SemanticVersion other) {
		if (major != other.major) {
			return Integer.compare(major, other.major);
		}
		if (minor != other.minor) {
			return Integer.compare(minor, other.minor);
		}
		return Integer.compare(patch, other.patch);
	}

	@Override
	public String toString() {
		return major + "." + minor + "." + patch;
	}

}
