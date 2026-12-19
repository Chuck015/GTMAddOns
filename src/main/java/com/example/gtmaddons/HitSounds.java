package com.example.gtmaddons;

import com.example.gtmaddons.gun.ShotTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.List;

/**
 * Settings > Hit sound: plays a sound of your choosing (played only on your
 * own client) when you hit another player. Which kinds of hit play it is set
 * per kind: headshot, body shot (a gun hit that wasn't a headshot) and melee.
 * Turning on all three plays it for every hit.
 *
 * A hit is a damage event caused by you on another player. GTM sends the same
 * damage type (player_attack) for guns, melee and, it seems, vehicles, so a
 * hit only counts when you did something that can have caused it (judge):
 *   - Gun: a shot of yours within SHOT_NANOS of it (LAUNCHER_NANOS for
 *     launchers, whose rockets fly), or a gun in hand with the trigger held. A
 *     headshot is the server's "&#8853;" subtitle arriving with the hit. The Net
 *     Launcher only counts on a player who's wearing a wingsuit or gliding.
 *   - Melee: a left click within CLICK_NANOS, a melee weapon in hand
 *     (ComboTracker.isMeleeItem), the hit straight from you and within
 *     MELEE_RANGE. Never in a vehicle.
 *   - Vehicle: in one without a gun in hand, attack or use held within
 *     VEHICLE_FIRE_NANOS. Counts on players, and on another vehicle (an
 *     entity that rides or is ridden) if GTM sends damage for it. Whatever else
 *     shows a vehicle was hit comes in through onVehicleSignal (VehicleSignals).
 * Anything else that is credited to you (running people over, crashes,
 * burning, damage that keeps ticking) is silent, and so are hits on people in
 * your own vehicle and on nameless NPCs. With dev mode's Damage filter on, our
 * dev log says why each hit did or didn't play (HIT SOUND lines).
 *
 * The damage packet can arrive just before its headshot marker, so a hit is
 * held for RESOLVE_NANOS (a frame or two) before it's judged and played.
 * Hits inside that window (a shotgun's pellets) play once.
 *
 * The sounds on offer are vanilla sounds that GTM's gun, boost and jetpack
 * sounds don't use, so the Sounds volume sliders never change them. They're
 * played locally, so ShotTracker never mistakes one for a gunshot.
 */
public final class HitSounds {

	public static final HitSounds INSTANCE = new HitSounds();

	/** A sound you can pick: what it's called in the menu, and its vanilla id. */
	public record Choice(String label, String id) {}

	public static final List<Choice> CHOICES = List.of(
			new Choice("Ding", "minecraft:entity.experience_orb.pickup"),
			new Choice("Hitmarker", "minecraft:block.note_block.hat"),
			new Choice("Bell", "minecraft:block.note_block.bell"),
			new Choice("Pling", "minecraft:block.note_block.pling"),
			new Choice("Chime", "minecraft:block.note_block.chime"),
			new Choice("Bit", "minecraft:block.note_block.bit"),
			new Choice("Xylophone", "minecraft:block.note_block.xylophone"),
			new Choice("Kick", "minecraft:block.note_block.basedrum"),
			new Choice("Level up", "minecraft:entity.player.levelup"),
			new Choice("Crit", "minecraft:entity.player.attack.crit"),
			new Choice("Anvil", "minecraft:block.anvil.land"),
			new Choice("Glass", "minecraft:block.glass.break"));

	private static final long RESOLVE_NANOS = 35_000_000L;
	/** A headshot marker this close to the hit (either side) belongs to it. */
	private static final long HEADSHOT_MATCH_NANOS = 100_000_000L;
	private static final String HEADSHOT_MARKER = "⊕";
	private static final long SHOT_NANOS = 400_000_000L, LAUNCHER_NANOS = 10_000_000_000L, CLICK_NANOS = 1_000_000_000L, VEHICLE_FIRE_NANOS = 3_000_000_000L;
	private static final double MELEE_RANGE = 10.0;

	private Settings settings;
	/** The hit being held: when it was seen (-1 = none), and what was true then. */
	private long pendingNanos = -1L;
	private boolean pendingVehicle, pendingMelee, pendingGunHeld, pendingWingsuit;
	private String pendingTarget = "";
	/** When attack or use was last held down. */
	private long fireKeyNanos = -1L;
	private long headshotNanos = -1L;

	private HitSounds() {}

	public void init(Settings settings) {
		this.settings = settings;
		// The old Hitmarker (entity.arrow.hit_player) is the same recording as Ding; keep those players on Ding.
		if ("minecraft:entity.arrow.hit_player".equals(settings.hitSoundId)) {
			settings.hitSoundId = "minecraft:entity.experience_orb.pickup";
			settings.save();
		}
	}

	/** The kinds of hit that can each have their own sound. */
	public enum Kind {
		HEADSHOT("Headshot"), BODY("Body shot"), MELEE("Melee"), VEHICLE("Vehicle");

		public final String label;

		Kind(String label) {
			this.label = label;
		}
	}

	/** Whether this kind of hit plays a sound at all. */
	public boolean enabledOf(Kind kind) {
		return switch (kind) {
			case HEADSHOT -> settings.hitSoundHeadshot;
			case BODY -> settings.hitSoundBody;
			case MELEE -> settings.hitSoundMelee;
			case VEHICLE -> settings.hitSoundVehicle;
		};
	}

	public void setEnabled(Kind kind, boolean on) {
		switch (kind) {
			case HEADSHOT -> settings.hitSoundHeadshot = on;
			case BODY -> settings.hitSoundBody = on;
			case MELEE -> settings.hitSoundMelee = on;
			case VEHICLE -> settings.hitSoundVehicle = on;
		}
	}

	/** The sound id for this kind: its own, or the body shot sound's until one is picked. */
	public String idOf(Kind kind) {
		String own = kind == Kind.HEADSHOT ? settings.hitSoundHeadshotId : kind == Kind.MELEE ? settings.hitSoundMeleeId : kind == Kind.VEHICLE ? settings.hitSoundVehicleId : null;
		return own != null ? own : settings.hitSoundId;
	}

	public float volumeOf(Kind kind) {
		float own = kind == Kind.HEADSHOT ? settings.hitSoundHeadshotVolume : kind == Kind.MELEE ? settings.hitSoundMeleeVolume : kind == Kind.VEHICLE ? settings.hitSoundVehicleVolume : -1.0f;
		return own >= 0.0f ? own : settings.hitSoundVolume;
	}

	public float pitchOf(Kind kind) {
		float own = kind == Kind.HEADSHOT ? settings.hitSoundHeadshotPitch : kind == Kind.MELEE ? settings.hitSoundMeleePitch : kind == Kind.VEHICLE ? settings.hitSoundVehiclePitch : -1.0f;
		return own > 0.0f ? own : settings.hitSoundPitch;
	}

	public void setId(Kind kind, String id) {
		switch (kind) {
			case HEADSHOT -> settings.hitSoundHeadshotId = id;
			case MELEE -> settings.hitSoundMeleeId = id;
			case VEHICLE -> settings.hitSoundVehicleId = id;
			case BODY -> settings.hitSoundId = id;
		}
	}

	public void setVolume(Kind kind, float volume) {
		switch (kind) {
			case HEADSHOT -> settings.hitSoundHeadshotVolume = volume;
			case MELEE -> settings.hitSoundMeleeVolume = volume;
			case VEHICLE -> settings.hitSoundVehicleVolume = volume;
			case BODY -> settings.hitSoundVolume = volume;
		}
	}

	public void setPitch(Kind kind, float pitch) {
		switch (kind) {
			case HEADSHOT -> settings.hitSoundHeadshotPitch = pitch;
			case MELEE -> settings.hitSoundMeleePitch = pitch;
			case VEHICLE -> settings.hitSoundVehiclePitch = pitch;
			case BODY -> settings.hitSoundPitch = pitch;
		}
	}

	/** Index into CHOICES of this kind's sound (the first if it's unknown). */
	public int selectedIndex(Kind kind) {
		String id = idOf(kind);
		for (int i = 0; i < CHOICES.size(); i++) {
			if (CHOICES.get(i).id().equals(id)) return i;
		}
		return 0;
	}

	/** A damage event from the server (game thread). */
	public void onDamage(Entity target, int causeId, int directId) {
		Minecraft client = Minecraft.getInstance();
		LocalPlayer me = client.player;
		if (settings == null || !settings.hitSound || me == null || causeId != me.getId()) return;
		if (target == null || target == me || pendingNanos >= 0) return;
		String name = target.getName().getString();
		boolean inVehicle = com.example.gtmaddons.gun.VehicleSignals.inVehicle(client);
		if (target instanceof Player) {
			if (name.isBlank()) return;
		} else if (!inVehicle || !(target.isPassenger() || target.isVehicle() || target instanceof net.minecraft.world.entity.Display)) {
			return;
		}
		pendingVehicle = inVehicle;
		if (me.isPassenger() && target.getRootVehicle() == me.getRootVehicle()) {
			com.example.gtmaddons.gun.DevLogger.INSTANCE.onHitSound("silent on " + name + ": in your own vehicle");
			return;
		}
		String held = me.getMainHandItem().isEmpty() ? "" : me.getMainHandItem().getHoverName().getString();
		pendingNanos = System.nanoTime();
		pendingTarget = name;
		pendingGunHeld = ShotTracker.parseAmmo(held) != null;
		pendingWingsuit = ShotTracker.isOnWingsuit(target);
		pendingMelee = directId == causeId && !pendingVehicle && ComboTracker.isMeleeItem(me.getMainHandItem()) && target.distanceTo(me) <= MELEE_RANGE;
	}

	private long vehicleSignalNanos = -1L;

	/** VehicleSignals saw the sign of a vehicle hit (remote config "vehicle_hit_signal"): plays if you fired lately, at most 10 a second. */
	public void onVehicleSignal(String channel) {
		if (settings == null || !settings.hitSound) return;
		long now = System.nanoTime();
		boolean play = within(fireKeyNanos, now, LAUNCHER_NANOS) && (vehicleSignalNanos < 0 || now - vehicleSignalNanos > 100_000_000L);
		com.example.gtmaddons.gun.DevLogger.INSTANCE.onVehicleLine("HIT SOUND  " + (play ? "Vehicle" : "silent") + " from signal " + channel);
		if (!play) return;
		vehicleSignalNanos = now;
		if (enabledOf(Kind.VEHICLE)) play(idOf(Kind.VEHICLE), volumeOf(Kind.VEHICLE), pitchOf(Kind.VEHICLE));
	}

	private static boolean within(long then, long hit, long limit) {
		return then >= 0 && Math.abs(hit - then) <= limit;
	}

	/** What the held hit was: HEADSHOT, BODY, MELEE, or null with the reason in why[0] when nothing you did explains it. */
	private Kind judge(String[] why) {
		ShotTracker shots = ShotTracker.INSTANCE;
		String gun = shots.lastShotGun(), lower = gun.toLowerCase(java.util.Locale.ROOT);
		boolean launcher = lower.contains("rpg") || lower.contains("launcher");
		boolean firing = within(fireKeyNanos, pendingNanos, SHOT_NANOS);
		boolean shot = within(shots.lastShotNanos(), pendingNanos, SHOT_NANOS) || (pendingGunHeld && firing);
		// A recent melee click beats a rocket fired seconds ago.
		boolean click = pendingMelee && within(ClickTracker.INSTANCE.lastLeftClickNanos(), pendingNanos, CLICK_NANOS);
		if (!shot && !click && launcher) shot = within(shots.lastShotNanos(), pendingNanos, LAUNCHER_NANOS);
		Kind shotKind = within(headshotNanos, pendingNanos, HEADSHOT_MATCH_NANOS) ? Kind.HEADSHOT : Kind.BODY;
		if (shot) {
			if (ShotTracker.countsOnlyWingsuitHits(gun) && !pendingWingsuit) {
				why[0] = "Net Launcher on someone without a wingsuit";
				return null;
			}
			why[0] = "your shot with " + (gun.isEmpty() ? "a gun" : gun);
			return shotKind;
		}
		if (pendingVehicle) {
			boolean fired = within(fireKeyNanos, pendingNanos, VEHICLE_FIRE_NANOS);
			why[0] = fired ? "firing in a vehicle" : "in a vehicle, not firing";
			return fired ? Kind.VEHICLE : null;
		}
		why[0] = click ? "melee" : pendingMelee ? "melee weapon in hand but no recent click" : "no shot or melee swing of yours fits";
		return click ? Kind.MELEE : null;
	}

	/** A subtitle from the server: the headshot marker arrives with the hit. */
	public void onSubtitle(Component text) {
		if (text.getString().contains(HEADSHOT_MARKER)) headshotNanos = System.nanoTime();
	}

	/** Judges and plays a held hit once its headshot marker had time to arrive. */
	public void onFrame(Minecraft client) {
		if (settings == null || !settings.hitSound) return;
		long now = System.nanoTime();
		if (com.example.gtmaddons.compat.Mc.screen(client) == null && (client.options.keyAttack.isDown() || client.options.keyUse.isDown())) fireKeyNanos = now;
		if (pendingNanos < 0) return;
		if (now - pendingNanos < RESOLVE_NANOS) return;

		String[] why = new String[1];
		Kind kind = judge(why);
		pendingNanos = -1L;
		com.example.gtmaddons.gun.DevLogger.INSTANCE.onHitSound((kind == null ? "silent" : kind.label) + " on " + pendingTarget + ": " + why[0]);
		if (kind != null && enabledOf(kind)) play(idOf(kind), volumeOf(kind), pitchOf(kind));
	}

	/** The loudest a hit sound can be set (500%); see play. */
	public static final float MAX_VOLUME = 5.0f;

	/** Plays a sound to you only, at the given volume (0-5, above 1 adds extra copies) and pitch. Also used to preview in the menu. */
	public static void play(String soundId, float volume, float pitch) {
		if (volume <= 0.0f) return;
		Identifier id = Identifier.tryParse(soundId);
		if (id == null) return;
		// Minecraft never plays a sound above 100%, so anything above that is played as extra copies on top of each other.
		for (float left = Math.min(volume, MAX_VOLUME); left > 0.0f; left -= 1.0f) {
			float part = Math.min(1.0f, left);
			Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(id), pitch, part));
		}
	}
}
