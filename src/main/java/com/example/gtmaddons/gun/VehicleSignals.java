package com.example.gtmaddons.gun;

import com.example.gtmaddons.HitSounds;
import com.example.gtmaddons.probe.Remote;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Watches for the sign that a vehicle weapon hit another vehicle. GTM's vehicle crosshair (not the player's) changes colour when a
 * rocket hits (reported 2026-12-18), but how it is drawn is not known yet, so everything it could be drawn with is watched while you
 * are in a vehicle:
 *   ACTION BAR, TITLE, SUBTITLE, BOSS BAR   each text, with the colour and font of every run
 *   PART own / PART ahead                   the look (text, item model, block, colours; not movement) of display entities in your
 *                                           vehicle, and of those near the middle of your view
 * Each change is described as "CHANNEL  look", looks written like {#FF5555 gtm:hud}text with special characters spelled out.
 *   - Dev filter Vehicles: a change of colours, or a character never seen in this ride, is logged at once as a SIGNAL line with the time
 *     since you last fired, so the one that means "hit" can be found.
 *   - Once found, the remote config's pattern "vehicle_hit_signal" is searched for in these descriptions: when a channel starts to
 *     match, HitSounds plays the Vehicle hit sound. With no pattern (now) nothing plays from here.
 * Costs nothing outside vehicles, and in them only runs when the filter is on or the pattern is set.
 */
public final class VehicleSignals {

	public static final VehicleSignals INSTANCE = new VehicleSignals();

	private static final long SCAN_NANOS = 50_000_000L, LOG_WINDOW_NANOS = 5_000_000_000L;
	private static final double AHEAD_RANGE = 96.0, AHEAD_COS = Math.cos(Math.toRadians(8));
	private static final int MAX_PARTS = 120, MAX_LOGS = 60;
	/** Synced data of a display entity from this id on is its look: glow colour, text, background, opacity. Below are place and timing. */
	private static final int FIRST_LOOK_ID = 22;

	private long lastScan, logWindow, lastFire = -1L;
	private int logged;
	private boolean active;
	private final Map<String, String> looks = new HashMap<>(), colours = new HashMap<>();
	private final Set<String> glyphs = new HashSet<>(), matching = new HashSet<>();

	private VehicleSignals() {}

	/** In a vehicle: riding an entity, or the camera is on another one. */
	public static boolean inVehicle(Minecraft client) {
		LocalPlayer me = client.player;
		if (me == null) return false;
		Entity camera = client.getCameraEntity();
		return me.isPassenger() || (camera != null && camera != me);
	}

	private static Pattern hitPattern() {
		return Remote.pattern("vehicle_hit_signal", null);
	}

	private boolean needed(Minecraft client) {
		return client.level != null && inVehicle(client) && (hitPattern() != null || DevLogger.INSTANCE.wants(DevFilter.VEHICLES));
	}

	/** It failed once: off until the game restarts, so it can never crash the game. */
	private boolean broken = false;

	private void guarded(Runnable part) {
		if (broken) return;
		try {
			part.run();
		} catch (RuntimeException | LinkageError e) {
			broken = true;
			org.slf4j.LoggerFactory.getLogger("gtmaddons").error("GTMAddOns: vehicle signals failed and are off until the game restarts", e);
			DevLogger.INSTANCE.onVehicleLine("CHECKER FAILED  vehicle signals: " + e);
		}
	}

	public void onFrame(Minecraft client) {
		guarded(() -> scan(client));
	}

	private void scan(Minecraft client) {
		if (!needed(client)) {
			if (active) {
				active = false;
				looks.clear();
				colours.clear();
				glyphs.clear();
				matching.clear();
			}
			return;
		}
		active = true;
		long now = System.nanoTime();
		if (client.options.keyAttack.isDown() || client.options.keyUse.isDown()) lastFire = now;
		if (now - lastScan < SCAN_NANOS) return;
		lastScan = now;
		Entity root = client.player.getRootVehicle();
		Vec3 eye = client.player.getEyePosition(), view = client.player.getViewVector(1.0f);
		int parts = 0;
		for (Entity e : client.level.entitiesForRendering()) {
			if (!(e instanceof Display)) continue;
			boolean own = e.getRootVehicle() == root;
			if (!own) {
				Vec3 to = e.position().subtract(eye);
				double d = to.length();
				if (d > AHEAD_RANGE || (d > 2.0 && to.dot(view) / d < AHEAD_COS)) continue;
			}
			if (++parts > MAX_PARTS) break;
			see((own ? "PART own #" : "PART ahead #") + e.getId(), look(e));
		}
	}

	/** A HUD text the server set (channel: ACTION BAR, TITLE, SUBTITLE, BOSS BAR x). */
	public void onText(String channel, Component text) {
		guarded(() -> {
			if (needed(Minecraft.getInstance())) see(channel, describe(text));
		});
	}

	public void onBossBar(ClientboundBossEventPacket packet) {
		if (broken || !needed(Minecraft.getInstance())) return;
		packet.dispatch(new ClientboundBossEventPacket.Handler() {
			@Override
			public void add(UUID id, Component name, float progress, net.minecraft.world.BossEvent.BossBarColor color, net.minecraft.world.BossEvent.BossBarOverlay overlay, boolean dark, boolean music, boolean fog) {
				onText("BOSS BAR " + id.toString().substring(0, 4), name);
			}

			@Override
			public void updateName(UUID id, Component name) {
				onText("BOSS BAR " + id.toString().substring(0, 4), name);
			}
		});
	}

	private void see(String channel, String look) {
		String before = looks.put(channel, look);
		if (look.equals(before)) return;
		Pattern hit = hitPattern();
		if (hit != null) {
			// Only when a channel starts to match, not for as long as it does; never for a channel's first look.
			boolean now = hit.matcher(channel + "  " + look).find();
			if (now && matching.add(channel) && before != null) HitSounds.INSTANCE.onVehicleSignal(channel);
			else if (!now) matching.remove(channel);
		}
		if (!DevLogger.INSTANCE.wants(DevFilter.VEHICLES)) return;
		String colour = coloursOf(look), colourBefore = colours.put(channel, colour);
		boolean fresh = newGlyphs(look);
		if (before == null || (colour.equals(colourBefore) && !fresh)) return;
		long now = System.nanoTime();
		if (now - logWindow > LOG_WINDOW_NANOS) {
			logWindow = now;
			logged = 0;
		}
		if (++logged > MAX_LOGS) return;
		DevLogger.INSTANCE.onVehicleLine(String.format(Locale.ROOT, "SIGNAL  %s  %s%s, %s\n             was %s\n             now %s", channel,
				colour.equals(colourBefore) ? "" : "colours changed ", fresh ? "new characters" : "",
				lastFire < 0 ? "not fired yet" : "fired " + (now - lastFire) / 1_000_000L + " ms ago", before, look));
	}

	private static String coloursOf(String look) {
		StringBuilder s = new StringBuilder();
		for (int i = look.indexOf("{#"); i >= 0; i = look.indexOf("{#", i + 1)) s.append(look, i, Math.min(look.length(), i + 8));
		return s.toString();
	}

	/** Remembers every special character with the run it is in; true if one is new in this ride. */
	private boolean newGlyphs(String look) {
		boolean fresh = false;
		String run = "";
		for (int i = 0; i < look.length(); i++) {
			if (look.startsWith("{#", i) && look.indexOf('}', i) > 0) run = look.substring(i, look.indexOf('}', i));
			if (look.startsWith("\\u", i)) {
				int end = i + 2;
				while (end < look.length() && end < i + 8 && Character.digit(look.charAt(end), 16) >= 0) end++;
				if (glyphs.size() < 5000 && glyphs.add(run + look.substring(i, end))) fresh = true;
			}
		}
		return fresh;
	}

	/** What a display entity shows, without where it is or how it moves. */
	private static String look(Entity e) {
		StringBuilder s = new StringBuilder();
		List<SynchedEntityData.DataValue<?>> data = e.getEntityData().getNonDefaultValues();
		if (data != null) for (SynchedEntityData.DataValue<?> v : data) {
			Object value = v.value();
			if (value instanceof Component c) s.append(' ').append(describe(c));
			else if (value instanceof ItemStack stack) s.append(' ').append(ItemLooks.model(stack));
			else if (value instanceof BlockState) s.append(' ').append(value);
			else if (v.id() >= FIRST_LOOK_ID && value instanceof Integer n) s.append(String.format(Locale.ROOT, " %d={#%06X}", v.id(), n & 0xFFFFFF));
			else if (v.id() >= FIRST_LOOK_ID && value instanceof Byte n) s.append(' ').append(v.id()).append('=').append(n);
		}
		return s.toString().trim();
	}

	/** Text with the colour and font of each run, e.g. {#FF5555 gtm:hud}\uE012; {#- ...} = no colour of its own. */
	static String describe(Component text) {
		StringBuilder s = new StringBuilder();
		String[] last = { "" };
		text.visit((Style style, String part) -> {
			if (part.isEmpty()) return Optional.empty();
			String run = "{#" + (style.getColor() != null ? String.format("%06X", style.getColor().getValue()) : "-") + " " + style.getFont() + "}";
			if (!run.equals(last[0])) s.append(run);
			last[0] = run;
			for (int i = 0; i < part.length(); ) {
				int cp = part.codePointAt(i);
				if (cp < 0x20 || cp >= 0x7F) s.append(String.format("\\u%04X", cp));
				else s.appendCodePoint(cp);
				i += Character.charCount(cp);
			}
			return Optional.empty();
		}, Style.EMPTY);
		return s.toString();
	}
}
