package kr.playcity.hangul;

import java.util.Arrays;
import java.util.regex.Pattern;

/** Per-widget cache of Unicode extended grapheme boundaries, including combining marks and emoji. */
public final class GraphemeCursor {
	private static final Pattern CLUSTER = Pattern.compile("\\X");
	private String text;
	private int[] boundaries = {0};

	public int offset(final String value, final int position, final int count) {
		update(value);
		int clamped = Math.clamp(position, 0, value.length());
		int at = Arrays.binarySearch(boundaries, clamped);
		if (count == 0) return clamped;
		if (at < 0) at = count > 0 ? -at - 2 : -at - 1;
		return boundaries[(int) Math.clamp((long) at + count, 0, boundaries.length - 1)];
	}

	public boolean isBoundary(final String value, final int position) {
		update(value);
		return Arrays.binarySearch(boundaries, position) >= 0;
	}

	private void update(final String value) {
		if (value.equals(text)) return;
		int[] positions = new int[value.length() + 1];
		int size = 1;
		var matcher = CLUSTER.matcher(value);
		while (matcher.find()) positions[size++] = matcher.end();
		boundaries = Arrays.copyOf(positions, size);
		text = value;
	}
}
