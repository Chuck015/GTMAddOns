package com.example.gtmaddons.gun;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Dev filter "Vehicles": how GTM's vehicles (the system of December 2026) look to the client, to build features on later. What can be
 * seen on screen (video, 2026-12-18): helicopters, planes and boats with cockpits; a panel with a damage silhouette, the keys held, an
 * attitude dial, weapon pips and the weapon's name; a radar; aiming brackets; fuel; hotbar slots for guns, rockets, flares, landing
 * gear, camera, changing seat and leaving. None of it says how the server sends it, which is what this writes down:
 *   VEHICLE enter   the whole stack you ride (every entity in it with its synced data, model and place) and the display entities close
 *                   by, again after a second and whenever the stack changes; your hotbar with every component
 *   VEHICLE ride    4 times a second: place, ground and climb speed, vehicle and view angles, keys, slot, camera; every change of the
 *                   HUD texts (action bar, titles, boss bars; invisible and custom-font characters spelled out) and of a hotbar slot;
 *                   cooldowns; the first time each sound and particle is seen
 *                   Also every damage event and, from VehicleSignals, SIGNAL lines: colour or character changes of the HUD and vehicle
 *                   parts, at once and with the time since you fired (the vehicle crosshair changes colour when a rocket hits)
 *   VEHICLE exit    totals: time, top speeds, sounds and particles with their counts
 *   VEHICLE other   the first time someone else's (or an empty) vehicle comes into view: its stack
 * You count as in a vehicle while you ride an entity or the camera is on an entity that isn't you. It only looks and writes to the
 * log; nothing is sent.
 */
final class VehicleLogger {

	private static final long SAMPLE_NANOS = 250_000_000L, FLUSH_NANOS = 5_000_000_000L, SCAN_NANOS = 500_000_000L, SLOTS_NANOS = 50_000_000L, HUD_NANOS = 250_000_000L;
	private static final double PARTS_RANGE = 12.0;
	private static final int MAX_PARTS = 60, MAX_STACK_DUMPS = 6, MAX_OTHERS = 60, MAX_VALUE = 700;

	private final DevLogger log;

	private boolean riding = false;
	private long startNanos, lastSample, lastFlush, lastScan, lastSlots, partsAgainAt;
	private int stackDumps;
	private String stackSignature = "";
	private Vec3 lastPos;
	private double topGround, topClimb, topFall;
	private final List<String> pending = new ArrayList<>();
	private final Map<String, String> hudLast = new HashMap<>();
	private final Map<String, Long> hudAt = new HashMap<>();
	private final Map<String, Integer> sounds = new TreeMap<>(), particles = new TreeMap<>();
	private final String[] slots = new String[9];
	/** Vehicles that aren't yours already written down, by root entity id. */
	private final Set<Integer> others = new HashSet<>();
	/** Boss bars on screen, so the ones already up when you get in are logged too. */
	private final Map<java.util.UUID, String> bossBars = new HashMap<>();

	VehicleLogger(DevLogger log) {
		this.log = log;
	}

	void onFrame(Minecraft client) {
		LocalPlayer me = client.player;
		if (me == null || client.level == null) {
			if (riding) exit("left the world");
			others.clear();
			bossBars.clear();
			return;
		}
		long now = System.nanoTime();
		Entity vehicle = vehicleOf(client, me);
		if (vehicle != null && !riding) enter(client, me, vehicle, now);
		else if (vehicle == null && riding) exit("got out");
		if (riding) ride(client, me, vehicle, now);
		if (now - lastScan >= SCAN_NANOS) {
			lastScan = now;
			scanOthers(client, me, vehicle);
		}
	}

	/** The filter was switched off: what is open gets written and forgotten. */
	void stop() {
		if (riding) exit("filter off");
		others.clear();
	}

	private static Entity vehicleOf(Minecraft client, LocalPlayer me) {
		if (me.isPassenger()) return me.getRootVehicle();
		Entity camera = client.getCameraEntity();
		return camera != null && camera != me ? camera.getRootVehicle() : null;
	}

	private void enter(Minecraft client, LocalPlayer me, Entity vehicle, long now) {
		riding = true;
		startNanos = lastFlush = now;
		lastSample = lastSlots = 0L;
		partsAgainAt = now + 1_000_000_000L;
		stackDumps = 0;
		lastPos = null;
		topGround = topClimb = topFall = 0;
		pending.clear();
		hudLast.clear();
		hudAt.clear();
		sounds.clear();
		particles.clear();
		java.util.Arrays.fill(slots, null);
		dumpStack(client, me, vehicle, "enter");
		for (String bar : bossBars.values()) pending.add(stamp(now) + "BOSS BAR already up  " + bar);
		DevLogger.chat("Vehicle: in " + id(vehicle) + ", logging", ChatFormatting.GRAY);
	}

	private void ride(Minecraft client, LocalPlayer me, Entity vehicle, long now) {
		String signature = signature(vehicle);
		if ((!signature.equals(stackSignature) || now >= partsAgainAt) && stackDumps < MAX_STACK_DUMPS) {
			partsAgainAt = Long.MAX_VALUE;
			dumpStack(client, me, vehicle, "parts");
		}
		boolean checkSlots = now - lastSlots >= SLOTS_NANOS;
		if (checkSlots) lastSlots = now;
		for (int i = 0; checkSlots && i < slots.length; i++) {
			ItemStack stack = me.getInventory().getItem(i);
			String look = ItemLooks.full(stack);
			if (look.equals(slots[i])) continue;
			slots[i] = look;
			pending.add(stamp(now) + "SLOT " + i + "  " + cut(look));
		}
		if (now - lastSample >= SAMPLE_NANOS) {
			Vec3 pos = vehicle.position();
			double ground = 0, climb = 0;
			if (lastPos != null && lastSample != 0L) {
				double s = (now - lastSample) / 1e9;
				Vec3 d = pos.subtract(lastPos);
				ground = Math.sqrt(d.x * d.x + d.z * d.z) / s;
				climb = d.y / s;
				topGround = Math.max(topGround, ground);
				topClimb = Math.max(topClimb, climb);
				topFall = Math.min(topFall, climb);
			}
			lastPos = pos;
			lastSample = now;
			Vec3 motion = vehicle.getDeltaMovement();
			Entity camera = client.getCameraEntity();
			pending.add(stamp(now) + String.format(Locale.ROOT,
					"at %.1f %.1f %.1f  ground %.1f b/s  climb %+.1f b/s  motion %.2f %.2f %.2f  vehicle yaw %.0f pitch %.0f  view yaw %.0f pitch %.0f  keys %s  slot %d  %s%s  hp %.1f",
					pos.x, pos.y, pos.z, ground, climb, motion.x, motion.y, motion.z, vehicle.getYRot(), vehicle.getXRot(), me.getYRot(), me.getXRot(),
					keys(client, me), me.getInventory().getSelectedSlot(), client.options.getCameraType(),
					camera != null && camera != me ? " camera on " + id(camera) : "", me.getHealth()));
		}
		if (now - lastFlush >= FLUSH_NANOS) flush("ride", now);
	}

	/** A line from elsewhere (damage, signals, hit sounds), only during a ride. */
	void note(String line) {
		if (riding && pending.size() < 600) pending.add(stamp(System.nanoTime()) + line);
	}

	private void exit(String why) {
		long now = System.nanoTime();
		riding = false;
		flush("ride", now);
		double seconds = (now - startNanos) / 1e9;
		log.writeBlock("VEHICLE exit", List.of(
				String.format(Locale.ROOT, "%s after %.1f s  top ground speed %.1f b/s, climb %.1f, fall %.1f", why, seconds, topGround, topClimb, topFall),
				"sounds " + sounds, "particles " + particles));
		stackSignature = "";
		DevLogger.chat(String.format(Locale.ROOT, "Vehicle: %s after %.0f s, top speed %.0f b/s", why, seconds, topGround), ChatFormatting.GRAY);
	}

	private void flush(String kind, long now) {
		lastFlush = now;
		if (pending.isEmpty()) return;
		log.writeBlock("VEHICLE " + kind, pending);
		pending.clear();
	}

	private String stamp(long now) {
		return String.format("+%6dms  ", (now - startNanos) / 1_000_000L);
	}

	private static String keys(Minecraft client, LocalPlayer me) {
		StringBuilder k = new StringBuilder();
		Input in = me.input.keyPresses;
		if (in.forward()) k.append('W');
		if (in.left()) k.append('A');
		if (in.backward()) k.append('S');
		if (in.right()) k.append('D');
		if (in.jump()) k.append("+space");
		if (in.shift()) k.append("+shift");
		if (in.sprint()) k.append("+sprint");
		if (client.options.keyAttack.isDown()) k.append("+attack");
		if (client.options.keyUse.isDown()) k.append("+use");
		return k.isEmpty() ? "-" : k.toString();
	}

	// ---- What the server sends ----

	/** A text on the HUD: channel is ACTION BAR, TITLE, SUBTITLE or BOSS BAR x. Changes only, at most 4 a second per channel. */
	void onHud(String channel, Component text) {
		if (!riding) return;
		long now = System.nanoTime();
		String value = cut(VehicleSignals.describe(text));
		if (value.equals(hudLast.get(channel)) || now - hudAt.getOrDefault(channel, 0L) < HUD_NANOS) return;
		hudLast.put(channel, value);
		hudAt.put(channel, now);
		pending.add(stamp(now) + channel + "  " + value);
	}

	void onBossBar(ClientboundBossEventPacket packet) {
		packet.dispatch(new ClientboundBossEventPacket.Handler() {
			@Override
			public void add(java.util.UUID id, Component name, float progress, BossEvent.BossBarColor color, BossEvent.BossBarOverlay overlay, boolean dark, boolean music, boolean fog) {
				bossBars.put(id, cut(DevLogger.describe(name)) + String.format(Locale.ROOT, "  %.3f %s %s", progress, color, overlay));
				onHud("BOSS BAR " + id.toString().substring(0, 4) + " " + color + " " + overlay, name);
			}

			@Override
			public void remove(java.util.UUID id) {
				bossBars.remove(id);
			}

			@Override
			public void updateName(java.util.UUID id, Component name) {
				bossBars.put(id, cut(DevLogger.describe(name)));
				onHud("BOSS BAR " + id.toString().substring(0, 4), name);
			}

			@Override
			public void updateProgress(java.util.UUID id, float progress) {
				onHud("BOSS BAR " + id.toString().substring(0, 4) + " progress", Component.literal(String.format(Locale.ROOT, "%.3f", progress)));
			}
		});
	}

	void onSound(String id, double distance, float volume, float pitch) {
		if (riding && sounds.merge(id, 1, Integer::sum) == 1) {
			pending.add(stamp(System.nanoTime()) + String.format(Locale.ROOT, "SOUND first  %s  %.1f blocks away  volume %.2f pitch %.2f", id, distance, volume, pitch));
		}
	}

	void onParticle(String id, int count) {
		if (riding && particles.merge(id, Math.max(1, count), Integer::sum) == Math.max(1, count)) pending.add(stamp(System.nanoTime()) + "PARTICLE first  " + id + " x" + count);
	}

	void onCooldown(String group, int ticks) {
		if (riding) pending.add(stamp(System.nanoTime()) + "COOLDOWN  " + group + "  " + ticks + " ticks");
	}

	// ---- Entities ----

	/** Someone else's vehicles, and empty ones: anything ridden by a player, or an entity carrying display entities. */
	private void scanOthers(Minecraft client, LocalPlayer me, Entity mine) {
		if (others.size() >= MAX_OTHERS) return;
		for (Entity e : client.level.entitiesForRendering()) {
			if (e.isPassenger() || e == me || e instanceof Player || e.getPassengers().isEmpty() || e == mine || others.contains(e.getId())) continue;
			String rider = null;
			int displays = 0;
			for (Entity p : (Iterable<Entity>) e.getPassengersAndSelf()::iterator) {
				if (p instanceof Player player) rider = player.getName().getString();
				if (isDisplay(p)) displays++;
			}
			if (rider == null && displays < 2) continue;
			others.add(e.getId());
			List<String> lines = new ArrayList<>();
			lines.add(String.format(Locale.ROOT, "%s  %.1f blocks away", rider != null ? "driven or ridden by " + rider : "empty", e.distanceTo(me)));
			stackLines(e, e, 0, lines);
			log.writeBlock("VEHICLE other", lines);
			if (others.size() >= MAX_OTHERS) return;
		}
	}

	private void dumpStack(Minecraft client, LocalPlayer me, Entity vehicle, String kind) {
		stackDumps++;
		stackSignature = signature(vehicle);
		List<String> lines = new ArrayList<>();
		Entity camera = client.getCameraEntity();
		lines.add("riding " + (me.getVehicle() != null ? id(me.getVehicle()) : "nothing") + ", root " + id(vehicle)
				+ ", camera " + (camera == null || camera == me ? "you" : id(camera)) + ", " + client.options.getCameraType());
		stackLines(vehicle, vehicle, 0, lines);
		Set<Integer> inStack = new HashSet<>();
		vehicle.getPassengersAndSelf().forEach(e -> inStack.add(e.getId()));
		for (Entity e : client.level.entitiesForRendering()) {
			if (lines.size() >= MAX_PARTS) {
				lines.add("(more left out)");
				break;
			}
			if (inStack.contains(e.getId()) || e instanceof Player || e.distanceTo(vehicle) > PARTS_RANGE) continue;
			if (isDisplay(e) || id(e).contains("armor_stand") || id(e).contains("interaction")) lines.add("  near  " + describe(e, vehicle));
		}
		log.writeBlock("VEHICLE " + kind, lines);
	}

	private static void stackLines(Entity e, Entity root, int depth, List<String> lines) {
		if (lines.size() >= MAX_PARTS) return;
		lines.add("  ".repeat(depth + 1) + describe(e, root));
		for (Entity p : e.getPassengers()) stackLines(p, root, depth + 1, lines);
	}

	/** The entities in a stack: a change (a part added, a seat taken) writes it again. */
	private static String signature(Entity vehicle) {
		StringBuilder s = new StringBuilder();
		vehicle.getPassengersAndSelf().forEach(e -> s.append(e.getId()).append(','));
		return s.toString();
	}

	private static boolean isDisplay(Entity e) {
		return e instanceof net.minecraft.world.entity.Display;
	}

	private static String id(Entity e) {
		return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath() + " #" + e.getId();
	}

	private static String describe(Entity e, Entity root) {
		Vec3 d = e.position().subtract(root.position());
		StringBuilder s = new StringBuilder(id(e));
		if (e instanceof Player p) return s + " player " + p.getName().getString();
		s.append(String.format(Locale.ROOT, "  offset %.2f %.2f %.2f  yaw %.0f pitch %.0f  box %.2fx%.2f", d.x, d.y, d.z, e.getYRot(), e.getXRot(), e.getBbWidth(), e.getBbHeight()));
		if (e.getCustomName() != null) s.append("  name ").append(DevLogger.describe(e.getCustomName()));
		List<SynchedEntityData.DataValue<?>> data = e.getEntityData().getNonDefaultValues();
		if (data != null) for (SynchedEntityData.DataValue<?> v : data) {
			Object value = v.value();
			String text = value instanceof ItemStack stack ? ItemLooks.full(stack) : value instanceof Component c ? DevLogger.describe(c) : String.valueOf(value);
			s.append("  ").append(v.id()).append('=').append(cut(text));
		}
		if (e instanceof LivingEntity living) for (EquipmentSlot slot : EquipmentSlot.values()) {
			ItemStack stack = living.getItemBySlot(slot);
			if (!stack.isEmpty()) s.append("  ").append(slot.getName()).append('=').append(cut(ItemLooks.full(stack)));
		}
		return s.toString();
	}

	private static String cut(String s) {
		return s.length() > MAX_VALUE ? s.substring(0, MAX_VALUE) + "...(" + s.length() + ")" : s;
	}
}
