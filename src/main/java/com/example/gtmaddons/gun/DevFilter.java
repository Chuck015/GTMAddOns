package com.example.gtmaddons.gun;

/**
 * Everything dev mode and QA mode can show. Each mode keeps its own on/off
 * choice per filter (Settings > Dev mode / QA mode menus, saved in
 * config/gtmaddons.json); a filter that's off hides that output from both
 * chat and the dev log. New filters are on by default.
 *
 * The check is DevLogger.wants(filter), which is also false whenever the
 * mode itself is off. Each filter has a Group, the tab it is on in the menu.
 */
public enum DevFilter {
	TRAJECTORY(Group.GENERAL, "Trajectory line", "A line in the world from your crosshair the moment you right-click with a gun, to compare with GTM's particle stream"),
	SHOTS(Group.GENERAL, "Shots & results", "Each shot, ShotTracker's verdict (hit / miss, headshot, kill, sounds, ping) and the per-gun summary in chat"),
	AIM(Group.GENERAL, "Crosshair aim", "Where your crosshair ray went at each shot: first block and every player it crosses"),
	DAMAGE(Group.GENERAL, "Damage & health", "Damage events and who caused them, entity status events, and health changes after a shot"),
	SOUNDS(Group.GENERAL, "Sounds", "Every sound the server plays, with its distance from you"),
	TRACERS(Group.GENERAL, "Gun tracers", "Each run of particles shaped like a gun tracer: particle types and their settings, length, direction, speed and the likely shooter, to tell GTM's legacy and new tracers apart"),
	GUN_ANIMATIONS(Group.GENERAL, "Gun animations", "How guns animate when you or players close by shoot, reload and aim: every model the held gun switches to and for how long, with the shots, ammo, sounds and cooldowns around it"),
	VEHICLES(Group.GENERAL, "Vehicles", "GTM's vehicles: what they are built of, your seat, camera and hotbar, the HUD texts, speed, climb, angles and keys 4 times a second, and the sounds and particles they use; also other vehicles that come into view"),
	PARTICLES(Group.GENERAL, "Particles", "Particle counts for each burst"),
	TITLES(Group.GENERAL, "Titles", "Titles and subtitles (WASTED, headshot marker...)"),
	MESSAGES(Group.GENERAL, "Chat & action bar", "Every chat and action-bar message, spelled out with fonts"),
	COOLDOWNS(Group.GENERAL, "Item cooldowns", "The server setting a weapon's cooldown (the sweep over the hotbar item)"),
	COMBOS(Group.JP, "Melee combos", "Finished combos and melee exchange summaries"),
	COMBO_TIMING(Group.JP, "Combo timing", "Each melee hit, blank swing and weapon cooldown: the server's time left against the combo timer's, the time since your last hit and the clicks between, to work out GTM's combo rules"),
	MELEE_DAMAGE(Group.JP, "Melee damage", "Each melee hit: damage actually dealt against what vanilla would deal (attack damage, charge, armor), flagged LOW DAMAGE when far under; plus the weapon's attribute modifiers and attack damage changes"),
	NET_LAUNCHER(Group.WING, "Net Launcher", "Each Net Launcher shot: counted as a hit or a miss and why (who was hit, wingsuit or not, timing), then a one-second follow-up on the target and the cobwebs around it"),
	PERFORMANCE(Group.GENERAL, "Performance", "Every 10 s: how much time the mod itself takes per frame (frame hooks and HUD), and the dev tools' own cost; chat only if it is 3% of a frame or more"),
	SWINGS(Group.JP, "Swing checks", "Left clicks that hit without a fresh swing animation, and weapon details"),
	WING_BOOST(Group.WING, "Wing boosts", "Each shift press while gliding: boost OK / NONE, angle, height and the height-limit estimate"),
	JETPACK(Group.JP, "Jetpack starts", "Double-tap jump with a jetpack: start OK / FAILED and the samples that led to it"),
	NEAR(Group.GENERAL, "/near capture", "GTM's reply to /near, with timing and hover / click details"),
	FIGHTS(Group.GENERAL, "Fights & combat tag", "Fight started / recorded / dropped and combat tag start / end, with reasons"),
	CATEGORY(Group.GENERAL, "PvP category", "A line whenever your PvP category changes, and what it's based on"),
	PRICES(Group.PVE, "Ingredient prices", "Chat messages naming the cotton seeds (common, uncommon, rare, legendary), watering can, pebbles, green dye, detergent or batteries: the dollar amounts in them, with the session's average, lowest and highest, and the whole message in gtmaddons-pve.log"),
	BUSINESS(Group.PVE, "Business information", "Opening the pressing, dying, cutting, washing, pot machine, the soap dispenser or the vacuum: everything in the GUI is written to gtmaddons-pve.log, the book in the top middle slot first, then every other item with its lore and data"),
	STALLS(Group.GENERAL, "Stalls", "Whenever the game freezes for over a quarter of a second: how long, when, whether a resource reload happened during it (server resource packs reload the game) and whether the connection was still up"),
	EQUIPMENT(Group.GENERAL, "Equipment", "What every loaded player wears and holds (all six slots, with full item detail) whenever it changes, your own whole inventory, and how far away players are loaded in (the RANGE lines)");

	/** The tab of the dev / QA menu a filter is on (same sections as the PVP settings). */
	public enum Group {
		WING("Wing"), JP("JP"), GENERAL("General"), PVE("PVE");

		public final String label;

		Group(String label) {
			this.label = label;
		}
	}

	public final Group group;
	public final String label;
	public final String description;

	DevFilter(Group group, String label, String description) {
		this.group = group;
		this.label = label;
		this.description = description;
	}
}
