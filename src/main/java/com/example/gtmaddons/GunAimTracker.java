package com.example.gtmaddons;

import com.example.gtmaddons.compat.Mc;
import com.example.gtmaddons.gun.ShotResult;
import com.example.gtmaddons.gun.ShotTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.regex.Pattern;

/**
 * How you aim guns during a fight - information only: stored with the fight next to the mouse numbers, nothing rates or flags anyone
 * with it. The target is the player nearest your crosshair (within MAX_ANGLE and RANGE). Not collected in vehicles or menus.
 *   - every tick with a gun out and the target in plain sight within TRACK_ANGLE: time, time on them, the angle to their middle and its
 *     spread, and how closely the crosshair follows them while they move across the view (gun_rel_dps next to gun_target_dps, and
 *     gun_lock_ms: time it moved with them almost exactly);
 *   - every shot: where the crosshair was when it was fired. The ammo count drops about a ping after the trigger, so the view is kept for
 *     a second (a ring of samples) and looked up at that moment: the angle, how high on the body, flicks (well off them shortly
 *     before, on them at the shot), flicks that went straight back, and hits with the crosshair nowhere near anyone;
 *   - the time from the crosshair reaching a player to pulling the trigger.
 */
public final class GunAimTracker {

	public static final GunAimTracker INSTANCE = new GunAimTracker();

	private static final double RANGE = 100.0, MAX_ANGLE = 30.0, TRACK_ANGLE = 15.0;
	private static final double LOCK_MIN_DPS = 20.0, LOCK_SHARE = 0.15, TICK_MS = 50.0;
	private static final double FLICK_FROM_DEG = 8.0, BACK_MIN_DEG = 5.0, BACK_SHARE = 0.2, OFF_HIT_DEG = 10.0;
	private static final long SAMPLE_NANOS = 5_000_000L, NEAR_NANOS = 40_000_000L, AROUND_NANOS = 150_000_000L, OFF_HIT_NANOS = 100_000_000L;
	private static final long MAX_REACT_NANOS = 1_000_000_000L;
	private static final int SAMPLES = 256;
	/** Weapons whose hits don't need the crosshair on anyone (blasts, homing). */
	private static final Pattern NOT_AIMED = Pattern.compile("(?i)launcher|grenade|rocket|rpg|missile|firework|flame|molotov|mine");

	/** Everything counted over one fight. */
	public static final class Stats {
		public int ticks, onTicks, trackTicks, lockTicks, shots, shotsOn, shotsNear, flicks, backs, turned, hits, offHits, reacts;
		public double err, errSq, rel, targetMove, shotErr, shotErrSq, height, heightSq, turn, react, reactSq;

		private static double r(double v) {
			return Math.round(v * 100.0) / 100.0;
		}

		private static double sd(double sum, double sq, int n) {
			return Math.sqrt(Math.max(0.0, sq / n - (sum / n) * (sum / n)));
		}

		void addTo(com.google.gson.JsonObject o) {
			if (ticks > 0) {
				o.addProperty("gun_ms", Math.round(ticks * TICK_MS));
				o.addProperty("gun_on_ms", Math.round(onTicks * TICK_MS));
				o.addProperty("gun_err", r(err / ticks));
				o.addProperty("gun_err_sd", r(sd(err, errSq, ticks)));
			}
			if (trackTicks > 0) {
				o.addProperty("gun_track_ms", Math.round(trackTicks * TICK_MS));
				o.addProperty("gun_target_dps", r(targetMove / trackTicks));
				o.addProperty("gun_rel_dps", r(rel / trackTicks));
				o.addProperty("gun_lock_ms", Math.round(lockTicks * TICK_MS));
			}
			if (shots > 0) {
				o.addProperty("gun_shots", shots);
				o.addProperty("gun_shots_near", shotsNear);
				o.addProperty("gun_shots_on", shotsOn);
				o.addProperty("gun_hits", hits);
				o.addProperty("gun_off_hits", offHits);
				o.addProperty("gun_flicks", flicks);
				o.addProperty("gun_flick_backs", backs);
			}
			if (turned > 0) o.addProperty("gun_turn_before", r(turn / turned));
			if (shotsNear > 0) {
				o.addProperty("gun_shot_err", r(shotErr / shotsNear));
				o.addProperty("gun_shot_err_sd", r(sd(shotErr, shotErrSq, shotsNear)));
			}
			if (shotsOn > 0) {
				o.addProperty("gun_height", r(height / shotsOn));
				o.addProperty("gun_height_sd", r(sd(height, heightSq, shotsOn)));
			}
			if (reacts > 0) {
				o.addProperty("gun_react_n", reacts);
				o.addProperty("gun_react_ms", r(react / reacts));
				o.addProperty("gun_react_sd", r(sd(react, reactSq, reacts)));
			}
		}
	}

	/** One look: the view, and the target's angle (NaN = no target), angle past their edge, and the crosshair's height on them (NaN = off). */
	private record Sample(long nanos, float yaw, float pitch, double err, double edge, double height) {}

	private Stats fight = null;
	private final Sample[] ring = new Sample[SAMPLES];
	private int next = 0, lastTick = -1, trackedId = -1, trackedTick = -2;
	private double trackedYaw, trackedPitch, trackedRelYaw, trackedRelPitch;
	private long lastSampleNanos = 0L, onSinceNanos = -1L;
	private boolean useWasDown = false;

	private GunAimTracker() {}

	public void onFightStart() {
		fight = new Stats();
		java.util.Arrays.fill(ring, null);
		next = 0;
		trackedId = -1;
		onSinceNanos = -1L;
	}

	public Stats onFightEnd() {
		Stats done = fight;
		fight = null;
		return done;
	}

	public void onFightDrop() {
		fight = null;
	}

	/** Every frame, before ShotTracker's (its results are looked up in the samples). */
	public void onFrame(Minecraft client) {
		boolean use = client.options.keyUse.isDown(), pulled = use && !useWasDown;
		useWasDown = use;
		LocalPlayer me = client.player;
		if (fight == null || me == null || client.level == null || Mc.screen(client) != null || me.isPassenger() || ShotTracker.INSTANCE.heldGun() == null) {
			trackedId = -1;
			onSinceNanos = -1L;
			return;
		}
		long now = System.nanoTime();
		if (!pulled && now - lastSampleNanos < SAMPLE_NANOS) return;
		lastSampleNanos = now;

		Vec3 eye = me.getEyePosition(), look = me.getViewVector(1.0f);
		Player target = null;
		double bestDot = Math.cos(Math.toRadians(MAX_ANGLE));
		for (Player p : client.level.players()) {
			if (p == me || p.isSpectator() || p.isDeadOrDying()) continue;
			Vec3 to = p.getBoundingBox().getCenter().subtract(eye);
			double d = to.length();
			if (d > RANGE || d < 0.01) continue;
			double dot = look.dot(to) / d;
			if (dot > bestDot) {
				bestDot = dot;
				target = p;
			}
		}
		double err = Double.NaN, edge = Double.NaN, height = Double.NaN;
		Vec3 center = null;
		if (target != null) {
			AABB box = target.getBoundingBox();
			center = box.getCenter();
			err = Math.toDegrees(Math.acos(Mth.clamp(bestDot, -1.0, 1.0)));
			edge = Math.max(0.0, err - Math.toDegrees(Math.atan2(box.getYsize() / 2 + 0.2, center.distanceTo(eye))));
			Vec3 at = box.clip(eye, eye.add(look.scale(RANGE + 5))).orElse(null);
			if (at != null) height = (at.y - box.minY) / box.getYsize();
		}
		ring[next++ % SAMPLES] = new Sample(now, me.getYRot(), me.getXRot(), err, edge, height);

		boolean on = !Double.isNaN(height);
		if (pulled && on && onSinceNanos >= 0 && now - onSinceNanos <= MAX_REACT_NANOS) {
			double ms = (now - onSinceNanos) / 1_000_000.0;
			fight.reacts++;
			fight.react += ms;
			fight.reactSq += ms * ms;
			// Only the first pull after reaching them; the next one needs the crosshair to leave and come back.
			onSinceNanos = 0L;
		}
		if (!on) onSinceNanos = -1L;
		else if (onSinceNanos < 0) onSinceNanos = now;

		if (me.tickCount != lastTick) {
			lastTick = me.tickCount;
			track(client, me, target, eye, center, err, on);
		}
	}

	private void track(Minecraft client, LocalPlayer me, Player target, Vec3 eye, Vec3 center, double err, boolean on) {
		if (target == null || err > TRACK_ANGLE || !(clear(client, me, eye, center) || clear(client, me, eye, target.getEyePosition()))) {
			trackedId = -1;
			return;
		}
		fight.ticks++;
		if (on) fight.onTicks++;
		fight.err += err;
		fight.errSq += err * err;
		Vec3 to = center.subtract(eye);
		double yaw = Math.toDegrees(Math.atan2(-to.x, to.z)), pitch = Math.toDegrees(-Math.atan2(to.y, Math.hypot(to.x, to.z)));
		double relYaw = Mth.wrapDegrees(yaw - me.getYRot()), relPitch = pitch - me.getXRot();
		if (trackedId == target.getId() && trackedTick == lastTick - 1) {
			double moved = Math.hypot(Mth.wrapDegrees(yaw - trackedYaw), pitch - trackedPitch) * 20;
			if (moved >= LOCK_MIN_DPS) {
				double rel = Math.hypot(Mth.wrapDegrees(relYaw - trackedRelYaw), relPitch - trackedRelPitch) * 20;
				fight.trackTicks++;
				fight.targetMove += moved;
				fight.rel += rel;
				if (rel <= moved * LOCK_SHARE) fight.lockTicks++;
			}
		}
		trackedId = target.getId();
		trackedTick = lastTick;
		trackedYaw = yaw;
		trackedPitch = pitch;
		trackedRelYaw = relYaw;
		trackedRelPitch = relPitch;
	}

	private static boolean clear(Minecraft client, LocalPlayer me, Vec3 from, Vec3 to) {
		return client.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, me)).getType() == HitResult.Type.MISS;
	}

	/** The sample nearest a moment, or null if none is close to it. */
	private Sample at(long nanos) {
		Sample best = null;
		for (Sample s : ring) {
			if (s != null && (best == null || Math.abs(s.nanos - nanos) < Math.abs(best.nanos - nanos))) best = s;
		}
		return best != null && Math.abs(best.nanos - nanos) <= NEAR_NANOS ? best : null;
	}

	private static double angle(Sample a, Sample b) {
		return Math.toDegrees(Math.acos(Mth.clamp(Vec3.directionFromRotation(a.pitch, a.yaw).dot(Vec3.directionFromRotation(b.pitch, b.yaw)), -1.0, 1.0)));
	}

	/** A shot is settled (ShotTracker listener, 150 ms after the ammo dropped). */
	public void onShot(ShotResult shot) {
		Minecraft client = Minecraft.getInstance();
		if (fight == null || client.level == null || NOT_AIMED.matcher(shot.gun()).find()) return;
		long seen = System.nanoTime() - (System.currentTimeMillis() - shot.timestampMillis()) * 1_000_000L;
		// The first shot of a trigger pull has its real click time; for the rest, a ping and half a server tick before the ammo dropped.
		long delayMs = Math.max(0, shot.pingMs()) + 25L;
		if (shot.responseMs() != null && shot.responseMs() <= delayMs + 150L) delayMs = shot.responseMs();
		long fired = seen - delayMs * 1_000_000L;
		Sample at = at(fired);
		if (at == null) return;
		fight.shots++;
		boolean on = !Double.isNaN(at.height);
		if (!Double.isNaN(at.err) && at.err <= TRACK_ANGLE) {
			fight.shotsNear++;
			fight.shotErr += at.err;
			fight.shotErrSq += at.err * at.err;
		}
		if (on) {
			fight.shotsOn++;
			fight.height += at.height;
			fight.heightSq += at.height * at.height;
		}
		Sample before = at(fired - AROUND_NANOS), after = at(fired + AROUND_NANOS);
		if (before != null) {
			double turn = angle(before, at);
			fight.turned++;
			fight.turn += turn;
			if (on && turn > BACK_MIN_DEG && (Double.isNaN(before.edge) || before.edge > FLICK_FROM_DEG)) fight.flicks++;
			if (turn > BACK_MIN_DEG && after != null && angle(before, after) < turn * BACK_SHARE) fight.backs++;
		}
		if (!shot.hit() || shot.target() == null || client.level.players().stream().noneMatch(p -> p.getName().getString().equals(shot.target()))) return;
		fight.hits++;
		// Off only if the crosshair was nowhere near anyone the whole time around the shot.
		for (Sample s : ring) {
			if (s != null && Math.abs(s.nanos - fired) <= OFF_HIT_NANOS && !Double.isNaN(s.edge) && s.edge <= OFF_HIT_DEG) return;
		}
		fight.offHits++;
	}
}
