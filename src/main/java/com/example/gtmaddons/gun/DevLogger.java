package com.example.gtmaddons.gun;

import com.example.gtmaddons.Settings;
import com.example.gtmaddons.compat.Mc;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Dev mode: detailed logging of everything around each gun shot, for
 * checking and tuning ShotTracker. Only accounts listed in the backend's
 * DEV_UUIDS can turn it on (Settings in the /gao menu).
 *
 * A shot is detected the same way ShotTracker does it: the held gun's ammo
 * readout drops while its name stays the same. For a couple of seconds
 * after each shot, everything that could be hit feedback is written to
 * gtmaddons-dev.log in the game folder: damage events (and who caused
 * them), entity status events, other entities' health changes, sounds,
 * particles, titles/subtitles, and action-bar/chat messages, plus what the
 * crosshair ray passes through. Melee hits, combo messages, wing boosts
 * and jetpack starts (see MovementDebugger) open a window too. ShotTracker's verdict for each shot is
 * added as a RESULT line, and a summary of each burst goes to chat.
 *
 * QA mode is the same thing without the log file: the chat lines still
 * appear, but nothing is written to disk.
 *
 * Network hooks (ClientPlayNetworkHandlerMixin) call the on* methods on
 * the game thread.
 */
public final class DevLogger {

	public static final DevLogger INSTANCE = new DevLogger();

	private static final Logger LOGGER = LoggerFactory.getLogger("gtmaddons");
	private static final long WINDOW_NANOS = 2_000_000_000L;
	private static final double AIM_RANGE = 256.0;
	private static final double HEALTH_RANGE = 128.0;
	private static final String LOG_FILE = "gtmaddons-dev.log";

	private Settings settings;
	private boolean enabled = false;
	private boolean saveLog = true;
	private final MovementDebugger movement = new MovementDebugger(this);
	private final SwingDebugger swing = new SwingDebugger(this);
	private final TracerLogger tracers = new TracerLogger(this);
	private final GunAnimationLogger gunAnimations = new GunAnimationLogger(this);
	private final VehicleLogger vehicles = new VehicleLogger(this);
	private final MeleeDamageDebugger melee = new MeleeDamageDebugger(this);
	private final NetLauncherDebugger netLauncher = new NetLauncherDebugger(this);
	private final NearLogger near = new NearLogger(this);
	private final EquipmentLogger equipment = new EquipmentLogger(this);
	private final PveLogger pve = new PveLogger(this);
	private com.example.gtmaddons.PvpCategory lastCategory = null;

	// Shot detection
	private String lastGun = null;
	private Integer lastAmmo = null;

	// Burst summary for chat, built from ShotTracker's results
	private final List<ShotResult> burstResults = new ArrayList<>();
	// Melee hits in the current window, for the chat line
	private int meleeDealt = 0;
	private int meleeTaken = 0;

	// Current logging window (open for a while after each shot)
	private int shotNumber = 0;
	private long windowStartNanos = 0L;
	private long windowEndNanos = 0L;
	private final List<String> lines = new ArrayList<>();
	private final Map<Integer, Float> healthAtShot = new HashMap<>();
	private final Map<String, Integer> particleCounts = new HashMap<>();

	private DevLogger() {}

	public boolean isEnabled() {
		return enabled;
	}

	/** False in QA mode: the same chat lines, but nothing written to disk. */
	public boolean isSavingLog() {
		return saveLog;
	}

	/** Dev mode (chat + log file) - see setEnabled(boolean, boolean) for QA mode. */
	public void setEnabled(boolean enabled) {
		setEnabled(enabled, true);
	}

	/** saveLog false is QA mode: chat lines only, no log file. */
	public void setEnabled(boolean enabled, boolean saveLog) {
		// Finish the current window under the old mode (switching dev <-> QA too).
		if (!enabled || saveLog != this.saveLog) {
			flushWindow();
			guarded(DevFilter.VEHICLES, vehicles::stop);
			guarded(DevFilter.GUN_ANIMATIONS, gunAnimations::stop);
		}
		if (enabled && !this.enabled) {
			movement.reset();
			equipment.reset();
		}
		this.enabled = enabled;
		this.saveLog = saveLog;
		lastAmmo = null;
	}

	public Path logPath() {
		return Minecraft.getInstance().gameDirectory.toPath().resolve(LOG_FILE);
	}

	/** Where the on/off choice for each filter is saved. */
	public void init(Settings settings) {
		this.settings = settings;
	}

	/**
	 * Whether this filter's output should show right now: dev or QA mode is on
	 * AND the filter is switched on in that mode's menu. Every chat line and
	 * log line goes through this, so an off filter hides it from both.
	 */
	public boolean wants(DevFilter filter) {
		return enabled && (settings == null || settings.filterOn(!saveLog, filter));
	}

	/** Checkers that failed once: off until the game restarts. */
	private final java.util.Set<DevFilter> broken = java.util.EnumSet.noneOf(DevFilter.class);

	/** Runs part of a checker; if it fails, that checker is switched off for this session instead of crashing the game. */
	private void guarded(DevFilter filter, Runnable part) {
		if (broken.contains(filter)) return;
		try {
			part.run();
		} catch (RuntimeException | LinkageError e) {
			broken.add(filter);
			LOGGER.error("GTMAddOns: the dev filter {} failed and is off until the game restarts", filter, e);
			writeBlock("CHECKER FAILED  " + filter, List.of(e + " at " + (e.getStackTrace().length > 0 ? e.getStackTrace()[0] : "?")));
		}
	}

	private boolean windowOpen() {
		return enabled && windowEndNanos != 0L && System.nanoTime() < windowEndNanos;
	}

	// ---- Per frame ----

	// ---- Performance (dev filter "Performance") ----

	public static final int PERF_HOOKS = 0, PERF_DEV = 1, PERF_HUD = 2;
	private static final long PERF_REPORT_NANOS = 10_000_000_000L;
	private final long[] perfTotal = new long[3];
	private final long[] perfMax = new long[3];
	private int perfFrames = 0;
	private long perfWindowStart = 0L;

	/** Time one of the mod's per-frame parts took (see PERF_*); a report is written every 10 seconds. */
	public void perf(int part, long nanos) {
		if (!wants(DevFilter.PERFORMANCE)) return;
		perfTotal[part] += nanos;
		perfMax[part] = Math.max(perfMax[part], nanos);
		if (part == PERF_HOOKS) perfFrames++;
		long now = System.nanoTime();
		if (perfWindowStart == 0L) perfWindowStart = now;
		if (now - perfWindowStart >= PERF_REPORT_NANOS && perfFrames > 0) reportPerf(now);
	}

	private void reportPerf(long now) {
		double seconds = (now - perfWindowStart) / 1e9;
		int frames = perfFrames;
		double frameMs = 1000.0 * seconds / frames;
		double hooks = perfTotal[PERF_HOOKS] / 1e6 / frames, hooksMax = perfMax[PERF_HOOKS] / 1e6;
		double dev = perfTotal[PERF_DEV] / 1e6 / frames, devMax = perfMax[PERF_DEV] / 1e6;
		double hud = perfTotal[PERF_HUD] / 1e6 / frames, hudMax = perfMax[PERF_HUD] / 1e6;
		double mod = hooks + hud;
		double share = 100.0 * mod / frameMs;
		String line = String.format("PERF  last %.0f s, %d frames (%.0f fps): the mod costs %.3f ms a frame = %.2f%% of a %.1f ms frame"
				+ " | frame hooks %.3f ms avg / %.2f max, HUD %.3f ms avg / %.2f max"
				+ " | dev tools themselves %.3f ms avg / %.2f max (not counted above)",
				seconds, frames, frames / seconds, mod, share, frameMs, hooks, hooksMax, hud, hudMax, dev, devMax);
		openWindow(Minecraft.getInstance());
		add(line);
		// Chat only when it matters.
		if (share >= 3.0) chat(String.format("Performance: the mod uses %.2f%% of each frame (%.3f ms) - see the dev log", share, mod), ChatFormatting.RED);
		java.util.Arrays.fill(perfTotal, 0L);
		java.util.Arrays.fill(perfMax, 0L);
		perfFrames = 0;
		perfWindowStart = now;
	}

	// ---- Stalls (dev filter "Stalls") ----

	private static final long STALL_NANOS = 250_000_000L;
	private long lastFrameNanos = 0L;
	/** Set from the resource loading threads when the block textures are rebuilt (every resource reload). */
	private volatile long reloadNanos = 0L;
	private long reloadReportedNanos = 0L;

	/** A resource reload is happening (called from the cobweb sprite's creation, on a loading thread). */
	public void noteResourceReload() {
		reloadNanos = System.nanoTime();
	}

	/** Called first thing every frame: a long gap since the last frame in the world is a stall. */
	private void checkStall(Minecraft client) {
		long now = System.nanoTime();
		long previous = lastFrameNanos;
		lastFrameNanos = client.level != null ? now : 0L;
		long reload = reloadNanos;
		boolean reloaded = reload > reloadReportedNanos;
		if (reloaded) reloadReportedNanos = reload;
		if (!enabled || !wants(DevFilter.STALLS)) return;
		if (previous != 0L && now - previous >= STALL_NANOS) {
			long ms = (now - previous) / 1_000_000L;
			boolean reloadDuring = reload >= previous && reload <= now;
			String line = String.format("STALL  the game froze for %d ms (%.1f s), ending at %s | resource reload during it: %s | connected: %s",
					ms, ms / 1000.0, java.time.LocalTime.now().withNano(0), reloadDuring ? "YES" : "no", client.getConnection() != null ? "yes" : "no");
			writeBlock(null, List.of(line));
			if (ms >= 1000L) chat(line, ChatFormatting.RED);
		} else if (reloaded) {
			writeBlock(null, List.of("RELOAD  resources were reloaded (the block textures were rebuilt) at " + java.time.LocalTime.now().withNano(0)));
		}
	}

	public void onFrame(Minecraft client) {
		checkStall(client);
		if (!enabled) return;
		if (windowEndNanos != 0L && System.nanoTime() >= windowEndNanos) flushWindow();
		movement.onFrame(client);
		if (wants(DevFilter.SWINGS)) swing.onFrame(client);
		if (wants(DevFilter.TRACERS)) tracers.onFrame(client);
		if (wants(DevFilter.GUN_ANIMATIONS)) guarded(DevFilter.GUN_ANIMATIONS, () -> gunAnimations.onFrame(client));
		else guarded(DevFilter.GUN_ANIMATIONS, () -> gunAnimations.stop());
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onFrame(client));
		else guarded(DevFilter.VEHICLES, () -> vehicles.stop());
		if (wants(DevFilter.MELEE_DAMAGE)) melee.onFrame(client);
		if (wants(DevFilter.NET_LAUNCHER)) netLauncher.onFrame(client);
		near.onFrame();
		if (wants(DevFilter.EQUIPMENT)) equipment.onFrame(client);
		if (wants(DevFilter.BUSINESS)) pve.onFrame(client);
		reportCategoryChange(client);

		LocalPlayer player = client.player;
		if (player == null) {
			lastAmmo = null;
			return;
		}

		ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
		String name = held.isEmpty() ? "" : held.getHoverName().getString();
		Integer ammo = ShotTracker.parseAmmo(name);
		String gun = ammo != null ? ShotTracker.gunName(name) : null;
		if (gun != null && gun.equals(lastGun) && lastAmmo != null && ammo < lastAmmo) {
			onShot(client, held, lastAmmo, ammo);
		}
		if (windowOpen() && wants(DevFilter.DAMAGE)) checkHealthChanges(client);

		lastGun = gun;
		lastAmmo = ammo;
	}

	/** Better near hid a /near reply that came without a command (see NearList.isUnsolicitedReply). */
	public void noteHiddenNear(Component text) {
		if (!enabled || !wants(DevFilter.NEAR)) return;
		openWindow(client());
		add("HIDDEN near reply (no command was run in the 15 s before it): " + describe(text));
	}

	private static Minecraft client() {
		return Minecraft.getInstance();
	}

	/** A command you sent (without the slash) - /near's reply gets captured (see NearLogger). */
	public void onCommand(String command) {
		if (wants(DevFilter.NEAR)) near.onCommand(command);
	}

	/** A left click, just before the game handles it (see SwingDebugger). */
	public void beforeAttack(Minecraft client, int attackCooldown) {
		if (wants(DevFilter.SWINGS)) swing.beforeAttack(client, attackCooldown);
		if (wants(DevFilter.MELEE_DAMAGE)) melee.beforeAttack(client);
	}

	/** The same left click, just after. */
	public void afterAttack(Minecraft client) {
		if (wants(DevFilter.SWINGS)) swing.afterAttack(client);
	}

	/** Says in chat whenever your PvP category changes, and what it's based on. */
	private long lastCategoryCheckNanos = 0L;

	private void reportCategoryChange(Minecraft client) {
		if (client.player == null) return;
		// The category only changes when the inventory does: a few checks a second are plenty.
		long checkedAt = System.nanoTime();
		if (checkedAt - lastCategoryCheckNanos < 250_000_000L) return;
		lastCategoryCheckNanos = checkedAt;
		com.example.gtmaddons.PvpCategory category = com.example.gtmaddons.PvpCategory.classify(client.player);
		if (category == lastCategory) return;
		lastCategory = category;
		if (!wants(DevFilter.CATEGORY)) return;
		String why = com.example.gtmaddons.PvpCategory.explain(client.player);
		chat("PvP category: " + category.label + " | " + why, ChatFormatting.AQUA);
		if (windowOpen()) add("CATEGORY  " + category.label + "  " + why);
	}

	/** Dev info line in chat. */
	public static void chat(String message, ChatFormatting color) {
		Minecraft client = Minecraft.getInstance();
		if (client.player != null) Mc.chat(client.player, Component.literal(prefix() + message).withStyle(color));
	}

	/** "[Dev] " in dev mode, "[QA] " in QA mode, so chat shows which one is on. */
	private static String prefix() {
		return INSTANCE.saveLog ? "[Dev] " : "[QA] ";
	}

	/** A finished melee combo (see ComboTracker). */
	public void onComboResult(com.example.gtmaddons.ComboTracker.ComboResult combo) {
		if (!wants(DevFilter.COMBOS)) return;
		openWindow(Minecraft.getInstance());
		String line = String.format("[%s] %s  %d %s (%s)  -> %s", combo.category().label,
				combo.enemy() ? combo.opponent() + "'s combo on you" : "your combo on " + combo.opponent(),
				combo.hits(), combo.hits() == 1 ? "hit" : "hits", combo.firstHit() ? "first hit" : "from a break",
				combo.broken() ? (combo.enemy() ? "BROKEN by you" : "BROKEN by them") : "ended unbroken");
		add("COMBO  " + line);
		chat("Combo " + line, ChatFormatting.GRAY);
	}

	/** One step of a melee exchange, for working out GTM's combo rules (see ComboTracker). The busiest lines stay out of chat. */
	public void onComboTiming(String line, boolean inChat) {
		openWindow(Minecraft.getInstance());
		add("COMBO TIMING  " + line);
		if (inChat) chat("Combo " + line, ChatFormatting.GRAY);
	}

	/** ShotTracker's verdict for a shot, added to the log and the chat summary. */
	public void onShotResult(ShotResult r) {
		if (!enabled) return;
		burstResults.add(r);
		String netReason = ShotTracker.INSTANCE.takeNetNote();
		if (netReason != null && wants(DevFilter.NET_LAUNCHER)) netLauncher.onResult(Minecraft.getInstance(), r, netReason);
		if (!windowOpen() || !wants(DevFilter.SHOTS)) return;
		StringBuilder line = new StringBuilder("RESULT  [").append(r.category().label).append("] ").append(r.gun()).append(": ");
		if (r.hit()) {
			line.append("HIT ").append(r.target());
			if (!Double.isNaN(r.distance())) line.append(String.format(" at %.1f blocks", r.distance()));
			if (r.headshot()) line.append(", HEADSHOT");
			if (r.kill()) line.append(", KILL");
		} else {
			line.append("MISS");
		}
		line.append("  gunshot sound=").append(r.gunshotSound() != null ? r.gunshotSound() : "none");
		if (!r.otherSounds().isEmpty()) line.append("  other sounds=").append(r.otherSounds());
		if (r.responseMs() != null) line.append("  response=").append(r.responseMs()).append("ms");
		line.append("  ping=").append(r.pingMs()).append("ms");
		if (r.speedAfterBps() != null) line.append(String.format("  speed %.1f -> %.1f b/s", r.speedBeforeBps(), r.speedAfterBps()));
		add(line.toString());
	}

	/** Opens (or extends) the logging window. */
	void openWindow(Minecraft client) {
		if (!windowOpen()) {
			flushWindow();
			windowStartNanos = System.nanoTime();
			snapshotHealth(client);
		}
		windowEndNanos = System.nanoTime() + WINDOW_NANOS;
	}

	private void onShot(Minecraft client, ItemStack gun, int ammoBefore, int ammoAfter) {
		openWindow(client);
		shotNumber++;
		if (wants(DevFilter.NET_LAUNCHER) && ShotTracker.countsOnlyWingsuitHits(ShotTracker.gunName(gun.getHoverName().getString()))) netLauncher.onShot(client);

		if (wants(DevFilter.SHOTS)) {
			add(String.format("SHOT #%d  gun=\"%s\"  ammo %d -> %d", shotNumber, gun.getHoverName().getString(), ammoBefore, ammoAfter));
		}
		if (wants(DevFilter.AIM)) describeAim(client);
	}

	// ---- Network events (game thread) ----

	/**
	 * Any hit you deal or take opens a window too (melee has no ammo to
	 * watch), so JP fights and combos get logged. Hits that don't register
	 * ("blank" hits) send no damage event, so they won't appear here.
	 */
	public void onEntityDamage(int entityId, String damageType, int causeId, int directId) {
		Minecraft client = Minecraft.getInstance();
		int me = client.player != null ? client.player.getId() : -1;
		boolean involvesMe = entityId == me || causeId == me;
		if (wants(DevFilter.SWINGS)) swing.onAnyDamage(entityId, causeId);
		onVehicleLine(String.format("DAMAGE  on %s%s  type=%s  by %s%s  direct %s", entityName(entityId), entityId == me ? " (YOU)" : "", damageType, entityName(causeId), causeId == me ? " (YOU)" : "", entityName(directId)));
		if (involvesMe) {
			openWindow(client);
			if (causeId == me && entityId != me && wants(DevFilter.SWINGS)) swing.onHit(entityName(entityId));
			if (causeId == me && entityId != me && wants(DevFilter.MELEE_DAMAGE)) melee.onHit(client, entityId, damageType);
			if (causeId == me) meleeDealt++;
			if (entityId == me) meleeTaken++;
		}
		if (!windowOpen() || !wants(DevFilter.DAMAGE)) return;
		add(String.format("DAMAGE  target=%s%s  type=%s  cause=%s%s  direct=%s%s  attacker holding=\"%s\"%s",
				entityName(entityId), entityId == me ? " (YOU)" : "", damageType,
				entityName(causeId), causeId == me ? " (YOU)" : "",
				entityName(directId), directId == me ? " (YOU)" : "",
				heldItemName(causeId), targetGear(entityId)));
	}

	/**
	 * For a player target: what's in their chest slot and whether they count
	 * as on a wingsuit (the Net Launcher only counts hits on those).
	 */
	/** Why a hit of yours did or didn't play the hit sound (HitSounds). */
	public void onHitSound(String line) {
		if (windowOpen() && wants(DevFilter.DAMAGE)) add("HIT SOUND  " + line);
	}

	private static String targetGear(int entityId) {
		Minecraft client = Minecraft.getInstance();
		Entity entity = entityId >= 0 && client.level != null ? client.level.getEntity(entityId) : null;
		if (!(entity instanceof Player player)) return "";
		ItemStack chest = player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
		return String.format("  target chest=\"%s\" gliding=%s on-wingsuit=%s",
				chest.isEmpty() ? "-" : chest.getHoverName().getString(), player.isFallFlying(), ShotTracker.isOnWingsuit(player));
	}

	/**
	 * Every action-bar message, straight from the HUD (server action bars
	 * don't go through the chat event). Combo and hit-cooldown messages open
	 * a window by themselves.
	 */
	public void onActionBar(Component text) {
		if (!enabled) return;
		near.onMessage(text, true);
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onHud("ACTION BAR", text));
		if (wants(DevFilter.SWINGS)) swing.onActionBar(text.getString());
		String lower = text.getString().toLowerCase(java.util.Locale.ROOT);
		if (lower.contains("combo") || lower.contains("recovering")) openWindow(Minecraft.getInstance());
		if (!windowOpen() || !wants(DevFilter.MESSAGES)) return;
		add("ACTION_BAR  " + describe(text));
	}

	private static String heldItemName(int entityId) {
		Minecraft client = Minecraft.getInstance();
		Entity entity = entityId >= 0 && client.level != null ? client.level.getEntity(entityId) : null;
		return entity instanceof LivingEntity living && !living.getMainHandItem().isEmpty()
				? living.getMainHandItem().getHoverName().getString()
				: "-";
	}

	public void onEntityStatus(Entity entity, byte status) {
		if (!windowOpen() || entity == null || !wants(DevFilter.DAMAGE)) return;
		add(String.format("ENTITY_STATUS  entity=%s  status=%d", describe(entity), status));
	}

	public void onSound(String soundId, String category, Vec3 position, float volume, float pitch) {
		if (!enabled) return;
		Minecraft client = Minecraft.getInstance();
		double distance = position != null && client.player != null ? client.player.getEyePosition().distanceTo(position) : Double.NaN;
		movement.onSound(soundId, distance);
		if (wants(DevFilter.GUN_ANIMATIONS)) guarded(DevFilter.GUN_ANIMATIONS, () -> gunAnimations.onSound(soundId, distance, volume, pitch));
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onSound(soundId, distance, volume, pitch));
		if (wants(DevFilter.SWINGS)) swing.onSound(soundId, distance);
		if (!windowOpen() || !wants(DevFilter.SOUNDS)) return;
		add(String.format("SOUND  %s  category=%s  volume=%.2f  pitch=%.2f  %s", soundId, category, volume, pitch,
				Double.isNaN(distance) ? "?" : String.format("%.1f blocks away", distance)));
	}

	public void onEntitySound(String soundId, String category, int entityId, float volume, float pitch) {
		if (!enabled) return;
		Minecraft client = Minecraft.getInstance();
		if (client.player != null && entityId == client.player.getId()) movement.onSound(soundId, 0.0);
		Entity source = client.level != null ? client.level.getEntity(entityId) : null;
		double distance = source != null && client.player != null ? source.distanceTo(client.player) : Double.NaN;
		if (wants(DevFilter.GUN_ANIMATIONS)) guarded(DevFilter.GUN_ANIMATIONS, () -> gunAnimations.onSound(soundId, distance, volume, pitch));
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onSound(soundId, distance, volume, pitch));
		if (!windowOpen() || !wants(DevFilter.SOUNDS)) return;
		add(String.format("SOUND  %s  category=%s  volume=%.2f  pitch=%.2f  from entity %s",
				soundId, category, volume, pitch, entityName(entityId)));
	}

	/** Every particle packet (game thread), for the gun tracer runs. */
	public void onParticlePacket(net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket packet) {
		if (wants(DevFilter.TRACERS)) tracers.onPacket(Minecraft.getInstance(), packet);
	}

	public void onParticle(String particleId, int count) {
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onParticle(particleId, count));
		if (!windowOpen() || !wants(DevFilter.PARTICLES)) return;
		// Particles come in bursts, so they're tallied and listed once per window.
		particleCounts.merge(particleId, Math.max(1, count), Integer::sum);
	}

	/**
	 * The server setting an item cooldown (the white sweep over a hotbar
	 * item). GTM's weapon cooldown matches "Target recovering", and this
	 * gives its exact length in ticks.
	 */
	public void onCooldown(String group, int ticks) {
		if (wants(DevFilter.GUN_ANIMATIONS)) guarded(DevFilter.GUN_ANIMATIONS, () -> gunAnimations.onCooldown(group, ticks));
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onCooldown(group, ticks));
		if (!windowOpen() || !wants(DevFilter.COOLDOWNS)) return;
		add(String.format("COOLDOWN  %s  %d ticks (%dms)", group, ticks, ticks * 50));
	}

	/** A line for the ride being logged (VehicleSignals, HitSounds). */
	public void onVehicleLine(String line) {
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.note(line));
	}

	/** Every boss bar change: GTM's vehicle HUD may be drawn with them. */
	public void onBossBar(net.minecraft.network.protocol.game.ClientboundBossEventPacket packet) {
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onBossBar(packet));
	}

	public void onTitle(String kind, Component text) {
		if (wants(DevFilter.VEHICLES)) guarded(DevFilter.VEHICLES, () -> vehicles.onHud(kind, text));
		if (!windowOpen() || !wants(DevFilter.TITLES)) return;
		add(String.format("%s  %s", kind, describe(text)));
	}

	/** Chat messages. Action bars are logged by onActionBar, which sees all of them. */
	public void onMessage(Component text, boolean actionBar) {
		// Action bars reach the /near capture through onActionBar instead.
		if (enabled && !actionBar) near.onMessage(text, false);
		if (!actionBar && wants(DevFilter.PRICES)) pve.onChat(text.getString());
		if (actionBar || !windowOpen() || !wants(DevFilter.MESSAGES)) return;
		add("CHAT  " + describe(text));
	}

	// ---- Aim and health ----

	/** Records every player the crosshair ray passes through, and the first block in the way. */
	private void describeAim(Minecraft client) {
		LocalPlayer player = client.player;
		if (player == null || client.level == null) return;
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0f).scale(AIM_RANGE));

		BlockHitResult block = client.level.clip(new ClipContext(
				eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
		double blockDistance = block.getType() == HitResult.Type.MISS ? Double.MAX_VALUE : eye.distanceTo(block.getLocation());
		add(blockDistance == Double.MAX_VALUE
				? "  aim: no block within " + (int) AIM_RANGE + " blocks"
				: String.format("  aim: first block at %.1f blocks", blockDistance));

		boolean any = false;
		for (Player other : client.level.players()) {
			if (other == player) continue;
			AABB box = other.getBoundingBox();
			Optional<Vec3> hit = box.clip(eye, end);
			if (hit.isEmpty()) continue;
			any = true;
			double distance = eye.distanceTo(hit.get());
			double heightOnBody = hit.get().y - other.getY();
			add(String.format("  aim: crosses player %s at %.1f blocks, %.2f blocks up their body (%s)%s",
					other.getName().getString(), distance, heightOnBody,
					heightOnBody >= other.getBbHeight() - 0.5 ? "head area" : "body",
					distance > blockDistance ? " - BEHIND A BLOCK" : ""));
		}
		if (!any) add("  aim: no player in the crosshair ray");
	}

	private void snapshotHealth(Minecraft client) {
		healthAtShot.clear();
		if (client.level == null || client.player == null) return;
		for (Entity entity : client.level.entitiesForRendering()) {
			if (entity instanceof LivingEntity living && entity != client.player
					&& entity.distanceToSqr(client.player) < HEALTH_RANGE * HEALTH_RANGE) {
				healthAtShot.put(entity.getId(), living.getHealth());
			}
		}
	}

	private void checkHealthChanges(Minecraft client) {
		if (client.level == null) return;
		for (Map.Entry<Integer, Float> entry : healthAtShot.entrySet()) {
			if (client.level.getEntity(entry.getKey()) instanceof LivingEntity living) {
				float now = living.getHealth();
				if (now != entry.getValue()) {
					add(String.format("HEALTH  %s  %.1f -> %.1f", describe(living), entry.getValue(), now));
					entry.setValue(now);
				}
			}
		}
	}

	// ---- Output ----

	/** The movement keys over a finished fight (see MovementInputTracker): a chat line and a block in the log. */
	public void fightMovement(String description, String json) {
		if (!wants(DevFilter.FIGHTS)) return;
		chat("Movement: " + description, ChatFormatting.GRAY);
		writeBlock("FIGHT MOVEMENT", List.of(description, json));
	}

	/** A finished fight's probe results (Probes: the remote config's tracking rules): a chat line and a block in the log. */
	public void fightProbes(String json) {
		if (!wants(DevFilter.FIGHTS)) return;
		chat("Probes: " + json, ChatFormatting.GRAY);
		writeBlock("FIGHT PROBES", List.of(json));
	}

	/** A finished fight's opponent, as classified from their gear (see GearTracker): a chat line and a block in the log. */
	public void fightGear(String opponent, String description, String json, String trackJson) {
		if (!wants(DevFilter.FIGHTS)) return;
		chat("Opponent " + (opponent != null ? opponent : "(unknown)") + " looked like: " + description, ChatFormatting.GRAY);
		writeBlock("FIGHT GEAR  " + (opponent != null ? opponent : "(unknown)"), List.of(description, json, "track: " + trackJson));
	}

	/** A screen was opened (or resized): the business information catcher looks at it (see PveLogger). */
	public void onScreenOpened(net.minecraft.client.gui.screens.Screen screen) {
		if (wants(DevFilter.BUSINESS)) pve.onScreenOpened(client(), screen);
	}

	/** Appends a block to gtmaddons-pve.log (the PVE tab's file). Nothing in QA mode, which never writes to disk. */
	void writePve(String title, List<String> blockLines) {
		if (!saveLog) return;
		StringBuilder out = new StringBuilder();
		out.append("==== ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append("  ").append(title).append(" ====\n");
		for (String line : blockLines) out.append(line).append('\n');
		out.append('\n');
		try {
			Files.writeString(logPath().resolveSibling("gtmaddons-pve.log"), out.toString(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			LOGGER.warn("GTMAddOns: couldn't write the PVE log: {}", e.toString());
		}
	}

	void add(String line) {
		long ms = (System.nanoTime() - windowStartNanos) / 1_000_000L;
		lines.add(String.format("+%5dms  %s", ms, line));
	}

	/**
	 * Appends "==== time  title ====" and the lines to the dev log. Does
	 * nothing in QA mode, which never writes to disk.
	 */
	void writeBlock(String title, List<String> blockLines) {
		if (!saveLog) return;
		StringBuilder out = new StringBuilder();
		out.append("==== ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
		if (title != null) out.append("  ").append(title);
		out.append(" ====\n");
		for (String line : blockLines) out.append(line).append('\n');
		out.append('\n');
		try {
			Files.writeString(logPath(), out.toString(), StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			LOGGER.warn("GTMAddOns: couldn't write dev log: {}", e.toString());
		}
	}

	private void flushWindow() {
		if (lines.isEmpty()) {
			windowEndNanos = 0L;
			return;
		}
		if (!particleCounts.isEmpty()) {
			lines.add("         PARTICLES  " + particleCounts);
		}

		writeBlock(null, lines);

		if (wants(DevFilter.SHOTS)) sendBurstSummary();
		if (burstResults.isEmpty() && meleeDealt + meleeTaken > 0 && wants(DevFilter.COMBOS)) {
			Minecraft client = Minecraft.getInstance();
			if (client.player != null) {
				// QA mode doesn't write the log, so don't say "logged".
				Mc.chat(client.player, Component.literal(String.format("%s%s a melee exchange: %d hits dealt, %d taken",
						prefix(), saveLog ? "logged" : "saw", meleeDealt, meleeTaken)).withStyle(ChatFormatting.GRAY));
			}
		}

		burstResults.clear();
		meleeDealt = 0;
		meleeTaken = 0;
		lines.clear();
		particleCounts.clear();
		healthAtShot.clear();
		windowEndNanos = 0L;
	}

	/**
	 * One chat line per PvP category and gun fired in the burst, e.g.
	 * "[Dev] Wing | Combat MG: 12 shots, 5 hits (42%), 1 HS, 1 kill | 18.4-26.3 blocks
	 *  | gunshot note_block.snare | response 47ms | ping 45ms"
	 */
	private void sendBurstSummary() {
		Minecraft client = Minecraft.getInstance();
		if (client.player == null || burstResults.isEmpty()) return;

		Map<String, List<ShotResult>> byGun = new java.util.LinkedHashMap<>();
		for (ShotResult r : burstResults) byGun.computeIfAbsent(r.category().label + " | " + r.gun(), k -> new ArrayList<>()).add(r);

		for (Map.Entry<String, List<ShotResult>> entry : byGun.entrySet()) {
			List<ShotResult> results = entry.getValue();
			int hits = 0, headshots = 0, kills = 0;
			double minDistance = Double.MAX_VALUE, maxDistance = 0;
			java.util.Set<String> sounds = new java.util.LinkedHashSet<>();
			Long response = null;
			for (ShotResult r : results) {
				if (r.hit()) {
					hits++;
					if (!Double.isNaN(r.distance())) {
						minDistance = Math.min(minDistance, r.distance());
						maxDistance = Math.max(maxDistance, r.distance());
					}
				}
				if (r.headshot()) headshots++;
				if (r.kill()) kills++;
				if (r.gunshotSound() != null) sounds.add(r.gunshotSound().replace("minecraft:", ""));
				for (String other : r.otherSounds()) sounds.add(other.replace("minecraft:", ""));
				if (response == null && r.responseMs() != null) response = r.responseMs();
			}

			StringBuilder msg = new StringBuilder(prefix()).append(entry.getKey()).append(": ")
					.append(results.size()).append(results.size() == 1 ? " shot, " : " shots, ")
					.append(hits).append(hits == 1 ? " hit" : " hits")
					.append(String.format(" (%.0f%%), %d HS, %d %s", hits * 100.0 / results.size(),
							headshots, kills, kills == 1 ? "kill" : "kills"));
			if (hits > 0 && maxDistance > 0) {
				msg.append(minDistance == maxDistance
						? String.format(" | %.1f blocks", minDistance)
						: String.format(" | %.1f-%.1f blocks", minDistance, maxDistance));
			}
			msg.append(" | sounds ").append(sounds.isEmpty() ? "none" : String.join(", ", sounds));
			if (response != null) msg.append(" | response ").append(response).append("ms");
			msg.append(" | ping ").append(results.get(results.size() - 1).pingMs()).append("ms");
			Mc.chat(client.player, Component.literal(msg.toString()).withStyle(ChatFormatting.GRAY));
		}
	}

	// ---- Helpers ----

	private static String entityName(int id) {
		if (id < 0) return "none";
		Minecraft client = Minecraft.getInstance();
		Entity entity = client.level != null ? client.level.getEntity(id) : null;
		return entity != null ? describe(entity) : "#" + id + "(unknown)";
	}

	private static String describe(Entity entity) {
		return entity.getName().getString() + "[" + entity.getType().toShortString() + " #" + entity.getId() + "]";
	}

	/**
	 * Text as plain characters, with anything invisible or from a custom
	 * font spelled out - hitmarkers are often a private-use character drawn
	 * from a resource-pack font, which would otherwise look empty.
	 */
	static String describe(Component text) {
		StringBuilder plain = new StringBuilder();
		List<String> fonts = new ArrayList<>();
		text.visit((Style style, String part) -> {
			for (int i = 0; i < part.length(); ) {
				int cp = part.codePointAt(i);
				if (cp < 0x20 || cp >= 0x7F) plain.append(String.format("\\u%04X", cp));
				else plain.appendCodePoint(cp);
				i += Character.charCount(cp);
			}
			String font = String.valueOf(style.getFont());
			if (!part.isEmpty() && !fonts.contains(font)) fonts.add(font);
			return Optional.empty();
		}, Style.EMPTY);
		return "\"" + plain + "\"  fonts=" + fonts;
	}
}
