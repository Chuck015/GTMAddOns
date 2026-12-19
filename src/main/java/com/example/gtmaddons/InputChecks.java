package com.example.gtmaddons;

import com.example.gtmaddons.compat.Mc;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Numbers per fight that tell a person's input from a program's - information only: stored with the fight next to the mouse and click
 * numbers, nothing rates or flags anyone with them.
 *   - hold_*: how long the attack button is held down per click with a melee weapon (average, spread, shortest, how many under
 *     SHORT_HOLD_MS, and the longest run of holds within SAME_MS of each other);
 *   - even_*: the longest run of clicks whose gaps stay within SAME_MS of the run's average, and the steadiest WINDOW gaps in a row;
 *   - click_nopress: attack clicks the game was handed without the button going down;
 *   - atk_*: your melee attacks on players the moment the game sends them: distance from your eyes to their hitbox as your own screen
 *     has them (so ping plays no part), and how many were past your reach, with the crosshair off them, without a click, or in a menu;
 *   - turn_*: turning the mouse did not make (see MouseTracker), split into toward and away from the player nearest your crosshair.
 * The game reads the mouse about once per frame, so times are only as fine as a frame: judge them next to frames / ms of the same fight.
 */
public final class InputChecks {

	public static final InputChecks INSTANCE = new InputChecks();

	private static final double SAME_MS = 2.0, SHORT_HOLD_MS = 10.0, BREAK_MS = 500.0;
	private static final int WINDOW = 10;
	private static final double OVER_REACH = 0.1, OFF_MARGIN = 0.3, RAY = 10.0;
	private static final long CLICK_NANOS = 1_000_000_000L;
	/** Other turning counts only with a player this near the crosshair; a bigger jump than MAX_TURN is a teleport, not aiming. */
	private static final double TURN_ANGLE = 30.0, TURN_RANGE = 100.0, MAX_TURN = 45.0;

	/** Everything counted over one fight. */
	public static final class Stats {
		public int holds, shortHolds, holdRunBest, evenRunBest, noPress, attacks, over, off, noClick, inMenu, toN, awayN;
		public double holdMs, holdSqMs, holdMin = -1, evenRunMs, windowSd = -1, windowCps, distSum, distMax, range, toDeg, awayDeg, gunToDeg, gunAwayDeg;
		private int holdRun = 0, evenGaps = 0, gapCount = 0;
		private double lastHold = -1, evenSum = 0;
		private final double[] gaps = new double[WINDOW];

		public void addHold(double ms) {
			if (ms > BREAK_MS) {
				lastHold = -1;
				holdRun = 0;
				return;
			}
			holds++;
			holdMs += ms;
			holdSqMs += ms * ms;
			if (holdMin < 0 || ms < holdMin) holdMin = ms;
			if (ms < SHORT_HOLD_MS) shortHolds++;
			holdRun = lastHold >= 0 && Math.abs(ms - lastHold) <= SAME_MS ? holdRun + 1 : 1;
			holdRunBest = Math.max(holdRunBest, holdRun);
			lastHold = ms;
		}

		/** The time between two clicks in a row. */
		public void addGap(double ms) {
			if (ms > BREAK_MS) {
				evenGaps = gapCount = 0;
				evenSum = 0;
				return;
			}
			if (evenGaps > 0 && Math.abs(ms - evenSum / evenGaps) > SAME_MS) {
				evenGaps = 0;
				evenSum = 0;
			}
			evenGaps++;
			evenSum += ms;
			if (evenGaps + 1 > evenRunBest) {
				evenRunBest = evenGaps + 1;
				evenRunMs = evenSum / evenGaps;
			}
			gaps[gapCount++ % WINDOW] = ms;
			if (gapCount < WINDOW) return;
			double sum = 0, sq = 0;
			for (double g : gaps) sum += g;
			double mean = sum / WINDOW;
			for (double g : gaps) sq += (g - mean) * (g - mean);
			double sd = Math.sqrt(sq / WINDOW);
			if (windowSd < 0 || sd < windowSd) {
				windowSd = sd;
				windowCps = mean > 0 ? 1000.0 / mean : 0;
			}
		}

		private static double r(double v) {
			return Math.round(v * 100.0) / 100.0;
		}

		void addTo(com.google.gson.JsonObject o) {
			if (holds > 0) {
				double mean = holdMs / holds;
				o.addProperty("hold_n", holds);
				o.addProperty("hold_ms", r(mean));
				o.addProperty("hold_sd", r(Math.sqrt(Math.max(0.0, holdSqMs / holds - mean * mean))));
				o.addProperty("hold_min", r(holdMin));
				o.addProperty("hold_short", shortHolds);
				o.addProperty("hold_run", holdRunBest);
			}
			if (evenRunBest > 0) {
				o.addProperty("even_run", evenRunBest);
				o.addProperty("even_run_ms", r(evenRunMs));
			}
			if (windowSd >= 0) {
				o.addProperty("even_win_sd", r(windowSd));
				o.addProperty("even_win_cps", r(windowCps));
			}
			if (noPress > 0) o.addProperty("click_nopress", noPress);
			if (attacks > 0) {
				o.addProperty("atk_n", attacks);
				o.addProperty("atk_dist", r(distSum / attacks));
				o.addProperty("atk_dist_max", r(distMax));
				o.addProperty("atk_range", r(range));
				o.addProperty("atk_over", over);
				o.addProperty("atk_off", off);
				o.addProperty("atk_noclick", noClick);
				o.addProperty("atk_menu", inMenu);
			}
			if (toN + awayN > 0) {
				o.addProperty("turn_to_n", toN);
				o.addProperty("turn_away_n", awayN);
				o.addProperty("turn_to_deg", r(toDeg));
				o.addProperty("turn_away_deg", r(awayDeg));
				o.addProperty("gun_turn_to_deg", r(gunToDeg));
				o.addProperty("gun_turn_away_deg", r(gunAwayDeg));
			}
		}
	}

	private Stats fight = null;
	private long downNanos = -1L, lastClickNanos = -1L;

	private InputChecks() {}

	public void onFightStart() {
		fight = new Stats();
		downNanos = lastClickNanos = -1L;
	}

	public Stats onFightEnd() {
		Stats done = fight;
		fight = null;
		return done;
	}

	public void onFightDrop() {
		fight = null;
	}

	private static boolean holdingMelee() {
		LocalPlayer me = Minecraft.getInstance().player;
		return me != null && ComboTracker.isMeleeItem(me.getMainHandItem());
	}

	/** The attack button went down (first = not a key repeat) or up (ClickTracker). */
	void onAttackButton(boolean down, boolean first) {
		if (fight == null) return;
		long now = System.nanoTime();
		if (down) {
			if (first) downNanos = holdingMelee() ? now : -1L;
		} else if (downNanos >= 0) {
			fight.addHold((now - downNanos) / 1_000_000.0);
			downNanos = -1L;
		}
	}

	/** An attack click with no screen open (ClickTracker). A held key's repeats are even by nature, so they are left out. */
	void onAttackClick(boolean repeat, boolean pressed) {
		if (fight == null || repeat || !holdingMelee()) return;
		long now = System.nanoTime();
		if (!pressed) fight.noPress++;
		if (lastClickNanos >= 0) fight.addGap((now - lastClickNanos) / 1_000_000.0);
		lastClickNanos = now;
	}

	/** The game is about to send an attack on an entity (AttackMixin). */
	public void onAttack(Entity target) {
		Minecraft client = Minecraft.getInstance();
		LocalPlayer me = client.player;
		if (fight == null || me == null || target == me || !(target instanceof Player) || !ComboTracker.isMeleeItem(me.getMainHandItem())) return;
		Vec3 eye = me.getEyePosition();
		AABB box = target.getBoundingBox();
		double dist = Math.sqrt(box.distanceToSqr(eye)), range = me.entityInteractionRange();
		fight.attacks++;
		fight.distSum += dist;
		fight.distMax = Math.max(fight.distMax, dist);
		fight.range = Math.max(fight.range, range);
		if (dist > range + OVER_REACH) fight.over++;
		AABB wide = box.inflate(OFF_MARGIN);
		if (!wide.contains(eye) && wide.clip(eye, eye.add(me.getViewVector(1.0f).scale(RAY))).isEmpty()) fight.off++;
		long click = ClickTracker.INSTANCE.lastLeftClickNanos();
		// Never a click at all means clicks aren't being seen, not that there were none.
		if (click >= 0 && System.nanoTime() - click > CLICK_NANOS) fight.noClick++;
		if (Mc.screen(client) != null) fight.inMenu++;
	}

	/** The view turned this much this frame without the mouse (MouseTracker, no screen open). */
	void onOtherTurn(LocalPlayer me, double otherYaw, double otherPitch) {
		Minecraft client = Minecraft.getInstance();
		if (fight == null || client.level == null || Math.hypot(otherYaw, otherPitch) > MAX_TURN) return;
		boolean melee = ComboTracker.isMeleeItem(me.getMainHandItem());
		boolean gun = !melee && com.example.gtmaddons.gun.ShotTracker.INSTANCE.heldGun() != null;
		if (!melee && !gun) return;
		Vec3 eye = me.getEyePosition();
		double best = TURN_ANGLE, change = 0;
		for (Player p : client.level.players()) {
			if (p == me || p.isSpectator() || p.isDeadOrDying()) continue;
			Vec3 to = p.getBoundingBox().getCenter().subtract(eye);
			if (to.lengthSqr() > TURN_RANGE * TURN_RANGE) continue;
			double yaw = Math.toDegrees(Math.atan2(-to.x, to.z)), pitch = Math.toDegrees(-Math.atan2(to.y, Math.hypot(to.x, to.z)));
			double after = Math.hypot(Mth.wrapDegrees(yaw - me.getYRot()), pitch - me.getXRot());
			double before = Math.hypot(Mth.wrapDegrees(yaw - me.getYRot() + otherYaw), pitch - me.getXRot() + otherPitch);
			// Chosen by where the crosshair was and is together, so the choice itself favours neither direction.
			if ((before + after) / 2 < best) {
				best = (before + after) / 2;
				change = before - after;
			}
		}
		if (change > 0) {
			fight.toN++;
			if (gun) fight.gunToDeg += change;
			else fight.toDeg += change;
		} else if (change < 0) {
			fight.awayN++;
			if (gun) fight.gunAwayDeg -= change;
			else fight.awayDeg -= change;
		}
	}
}
