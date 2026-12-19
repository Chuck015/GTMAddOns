package com.example.gtmaddons.gun;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Dev filter "Gun animations": how GTM animates guns when they shoot, reload and aim (the animations of December 2026). GTM's pack has
 * separate models for a gun's kick, aiming and reload steps, so an animation should show as the held item changing its model; this writes
 * down each change and how long every step stayed. For you and for players within OTHERS_RANGE holding a gun:
 *   a timeline opens with the first change (a shot, a model change, a reload sound or cooldown, starting to use the item or to sneak)
 *   and closes after QUIET_NANOS without one, as "GUN ANIM <gun>": every event with its time, then how long each model was shown, the
 *   shots, and for a reload the time from its last "reload" cooldown (or the first reload sound) until the ammo went up.
 * Yours also has GTM's sounds close by and the cooldowns it sets, so steps can be matched to them. The first time a model of a gun is
 * seen, everything the server set on the item is written ("NEW LOOK"). Looked at once per frame: steps shorter than a frame are missed.
 */
final class GunAnimationLogger {

	private static final long QUIET_NANOS = 1_200_000_000L, MAX_NANOS = 20_000_000_000L;
	private static final double OTHERS_RANGE = 24.0, OWN_SOUND_RANGE = 3.0;
	private static final int MAX_EVENTS = 250, MAX_LOOKS = 400;

	private final DevLogger log;
	private final Map<UUID, Track> tracks = new HashMap<>();
	/** Gun + model already written in full. */
	private final Set<String> looks = new HashSet<>();

	private final class Track {
		final String who;
		final boolean me;
		String gun, model, extras;
		int slot = -1;
		Integer ammo;
		boolean using, sneaking;
		long start, last, modelSince, reloadFrom;
		int shots, reloaded;
		double reloadMs = -1;
		final List<String> events = new ArrayList<>();
		final Map<String, long[]> shown = new LinkedHashMap<>();

		Track(String who, boolean me) {
			this.who = who;
			this.me = me;
		}

		void event(long now, String text) {
			if (start == 0L) {
				start = modelSince = now;
				events.add("       0ms  from model " + model);
			}
			last = now;
			if (events.size() < MAX_EVENTS) events.add(String.format("+%6dms  %s", (now - start) / 1_000_000L, text));
			else if (events.size() == MAX_EVENTS) events.add("(more left out)");
		}

		/** The model on show changes: adds the time the old one was up. */
		void leaveModel(long now) {
			if (start == 0L || model == null) return;
			long[] s = shown.computeIfAbsent(model, k -> new long[] { 0, Long.MAX_VALUE, 0 });
			long ns = now - modelSince;
			if (ns <= 0L) return;
			s[0]++;
			s[1] = Math.min(s[1], ns);
			s[2] = Math.max(s[2], ns);
			modelSince = now;
		}

		void close() {
			if (start == 0L) return;
			leaveModel(last);
			List<String> lines = new ArrayList<>(events);
			StringBuilder s = new StringBuilder("MODELS");
			shown.forEach((m, t) -> s.append(String.format(Locale.ROOT, "\n    %s  x%d, %d-%d ms", m, t[0], t[1] / 1_000_000L, t[2] / 1_000_000L)));
			lines.add(s.toString());
			lines.add(String.format(Locale.ROOT, "TOTAL  %d shots, %d models%s", shots, shown.size(), reloadMs >= 0 ? String.format(Locale.ROOT, ", reload of %d rounds took %.0f ms", reloaded, reloadMs) : ""));
			log.writeBlock("GUN ANIM  " + gun + "  " + who, lines);
			if (me && (reloadMs >= 0 || shown.size() > 1)) {
				DevLogger.chat(String.format(Locale.ROOT, "Gun animation: %s, %d shots, %d models%s", gun, shots, shown.size(), reloadMs >= 0 ? String.format(Locale.ROOT, ", reload %.0f ms", reloadMs) : ""), ChatFormatting.GRAY);
			}
			events.clear();
			shown.clear();
			start = reloadFrom = 0L;
			shots = reloaded = 0;
			reloadMs = -1;
		}
	}

	GunAnimationLogger(DevLogger log) {
		this.log = log;
	}

	void onFrame(Minecraft client) {
		LocalPlayer me = client.player;
		if (me == null || client.level == null) {
			stop();
			return;
		}
		long now = System.nanoTime();
		Set<UUID> here = new HashSet<>();
		for (Player p : client.level.players()) {
			if (p != me && p.distanceTo(me) > OTHERS_RANGE) continue;
			here.add(p.getUUID());
			watch(p, p == me, now);
		}
		for (Iterator<Map.Entry<UUID, Track>> it = tracks.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<UUID, Track> e = it.next();
			Track t = e.getValue();
			if (!here.contains(e.getKey())) {
				t.close();
				it.remove();
			} else if (t.start != 0L && (now - t.last > QUIET_NANOS || now - t.start > MAX_NANOS)) t.close();
		}
	}

	/** The filter was switched off, or you left the world. */
	void stop() {
		for (Track t : tracks.values()) t.close();
		tracks.clear();
	}

	private void watch(Player p, boolean me, long now) {
		ItemStack held = p.getMainHandItem();
		String name = held.isEmpty() ? "" : held.getHoverName().getString();
		Integer ammo = ShotTracker.parseAmmo(name);
		Track t = tracks.get(p.getUUID());
		if (ammo == null) {
			// Not a gun (any more). A reload that shows the gun under a name without ammo ends here too.
			if (t != null) {
				if (t.start != 0L) t.event(now, "put away for " + ItemLooks.model(held) + " \"" + name + "\"");
				t.close();
				tracks.remove(p.getUUID());
			}
			return;
		}
		String gun = ShotTracker.gunName(name), model = ItemLooks.model(held);
		String extras = "swing=" + held.get(DataComponents.SWING_ANIMATION) + " use=" + held.get(DataComponents.USE_EFFECTS) + " consumable=" + (held.get(DataComponents.CONSUMABLE) != null);
		int slot = me ? p.getInventory().getSelectedSlot() : 0;
		if (t == null || !gun.equals(t.gun) || slot != t.slot) {
			if (t != null) t.close();
			t = new Track(me ? "(you)" : p.getName().getString(), me);
			t.gun = gun;
			t.model = model;
			t.extras = extras;
			t.slot = slot;
			t.ammo = ammo;
			t.using = p.isUsingItem();
			t.sneaking = p.isShiftKeyDown();
			tracks.put(p.getUUID(), t);
			newLook(gun, model, held);
			return;
		}
		if (ammo < t.ammo) {
			t.event(now, "SHOT  ammo " + t.ammo + " -> " + ammo);
			t.shots++;
			t.reloadFrom = 0L;
		} else if (ammo > t.ammo) {
			t.event(now, "RELOADED  ammo " + t.ammo + " -> " + ammo);
			if (t.reloadFrom != 0L) t.reloadMs = (now - t.reloadFrom) / 1e6;
			t.reloaded = ammo - t.ammo;
			t.reloadFrom = 0L;
		}
		t.ammo = ammo;
		if (!model.equals(t.model)) {
			t.event(now, "MODEL  " + t.model + " -> " + model);
			t.leaveModel(now);
			t.model = model;
			newLook(gun, model, held);
		}
		if (!extras.equals(t.extras)) {
			t.event(now, "ITEM  " + t.extras + " -> " + extras);
			t.extras = extras;
		}
		boolean using = p.isUsingItem(), sneaking = p.isShiftKeyDown();
		if (using != t.using) t.event(now, using ? "USE starts" : "USE ends");
		if (sneaking != t.sneaking) t.event(now, sneaking ? "SNEAK starts" : "SNEAK ends");
		t.using = using;
		t.sneaking = sneaking;
	}

	private void newLook(String gun, String model, ItemStack held) {
		if (looks.size() >= MAX_LOOKS || !looks.add(gun + "|" + model)) return;
		log.writeBlock("GUN ANIM  NEW LOOK  " + gun, List.of(ItemLooks.full(held)));
	}

	private Track mine() {
		Minecraft client = Minecraft.getInstance();
		return client.player != null ? tracks.get(client.player.getUUID()) : null;
	}

	/** A sound close to you; a reload sound can be the first sign of a reload. */
	void onSound(String id, double distance, float volume, float pitch) {
		Track t = mine();
		if (t == null || !(distance <= OWN_SOUND_RANGE)) return;
		boolean reload = ShotTracker.isReloadSound(id);
		if (t.start == 0L && !reload) return;
		long now = System.nanoTime();
		t.event(now, String.format(Locale.ROOT, "SOUND  %s  volume %.2f pitch %.2f", id, volume, pitch));
		if (reload && t.reloadFrom == 0L) t.reloadFrom = now;
	}

	/** GTM's cooldowns. A gun's group is named like "gun:reload_650" (what the number means is not known yet). */
	void onCooldown(String group, int ticks) {
		Track t = mine();
		if (t == null) return;
		long now = System.nanoTime();
		t.event(now, "COOLDOWN  " + group + "  " + ticks + " ticks");
		if (group.contains("reload") && ticks > 0) t.reloadFrom = now;
	}
}
