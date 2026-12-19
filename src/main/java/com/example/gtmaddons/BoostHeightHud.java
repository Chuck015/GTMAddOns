package com.example.gtmaddons;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/**
 * Settings > Boost height: while gliding, shows whether you're low enough
 * for a wingsuit boost (shift) - under the crosshair, unless moved in
 * Settings > Move HUD.
 *
 * GTM only boosts below Y 250 (your feet, as on F3; raised from 200 in
 * December 2026, reported 2026-12-19). The old limit was found with dev mode on
 * 2026-09-27: boosts up to Y 199.9, none from Y 200.5 up. Height above the
 * ground doesn't matter.
 */
public final class BoostHeightHud {

	/** Boosting needs your Y below this. */
	private static final double BOOST_MAX_Y = 250.0;

	/** The height boosting stops at; the remote config's value "boost_max_y" replaces it if GTM moves it again. */
	public static double boostMaxY() {
		return com.example.gtmaddons.probe.Remote.num("boost_max_y", BOOST_MAX_Y);
	}

	private static Settings settings;
	/** When you were last gliding. */
	private static long lastGlideNanos = Long.MIN_VALUE / 2;

	private BoostHeightHud() {}

	public static void init(Settings modSettings) {
		settings = modSettings;
	}

	/** Gliding now, or within the set number of seconds after (Boost height limit's "Show after gliding"). */
	public static boolean shown(LocalPlayer player) {
		long now = System.nanoTime();
		if (player.isFallFlying()) {
			lastGlideNanos = now;
			return true;
		}
		int linger = settings != null ? settings.boostLingerSeconds : 0;
		return now - lastGlideNanos <= linger * 1_000_000_000L;
	}

	/** The line to show (drawn where HudLayout puts it), or null when not gliding (and not within the seconds after). */
	public static Component text(Minecraft client) {
		LocalPlayer player = client.player;
		if (player == null || !shown(player)) return null;

		double height = player.getY();
		boolean canBoost = height < boostMaxY();
		// Whole blocks like F3's block position: Y 249.9 shows as 249, 250.5 as 250.
		String label = String.format("%s · Y %d (limit %d)", canBoost ? "✔ Low enough to boost" : "✘ Too high to boost",
				(int) Math.floor(height), (int) boostMaxY());

		return Component.literal(label).withStyle(canBoost ? ChatFormatting.GREEN : ChatFormatting.RED);
	}
}
