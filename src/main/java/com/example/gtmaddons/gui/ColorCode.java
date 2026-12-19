package com.example.gtmaddons.gui;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Color codes as people copy them: #FF3030, FF3030, 0xFF3030, #F33, or 255, 48, 48 (also as rgb(255, 48, 48)). */
final class ColorCode {

	private static final Pattern HEX = Pattern.compile("(?:#|0x)?([0-9a-f]{6}|[0-9a-f]{3})");
	private static final Pattern RGB = Pattern.compile("(?:rgb)?\\(?\\s*(\\d{1,3})\\s*[, ]\\s*(\\d{1,3})\\s*[, ]\\s*(\\d{1,3})\\s*\\)?");

	private ColorCode() {}

	/** The color as 0xRRGGBB, or null if the text isn't a color code. */
	static Integer parse(String text) {
		String t = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
		Matcher hex = HEX.matcher(t);
		if (hex.matches()) {
			String h = hex.group(1);
			if (h.length() == 3) h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
			return Integer.parseInt(h, 16);
		}
		Matcher rgb = RGB.matcher(t);
		if (!rgb.matches()) return null;
		int r = Integer.parseInt(rgb.group(1)), g = Integer.parseInt(rgb.group(2)), b = Integer.parseInt(rgb.group(3));
		return r > 255 || g > 255 || b > 255 ? null : r << 16 | g << 8 | b;
	}

	static String format(int rgb) {
		return String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF);
	}
}
