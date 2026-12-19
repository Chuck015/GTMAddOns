package com.example.gtmaddons;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.Set;

/**
 * The "Player outlines" mod (PVP > General): a coloured outline around other players, like Valorant's enemy outlines, that never shows
 * through walls. Built on the game's own entity outline (the Glowing effect), with two changes that make it safe:
 *
 *   1. Depth tested. Vanilla draws outlines with no depth test, which is why Glowing shows through walls. OutlinePipelineMixin (one per
 *      game version) rebuilds the two outline pipelines with a depth test, and OutlineDepthMixin copies the world's depth into the outline
 *      image right before entities are drawn (copyDepth). So only the parts of a player you can actually see are outlined: a player
 *      fully behind a wall gets no outline at all, one half behind a wall only around the visible half. Blocks that are drawn solid
 *      (glass and leaves included) hide the outline the same way.
 *   2. Line of sight. A player is only outlined while there is a clear line (block colliders) from your eyes to their head, body or
 *      feet, worked out every frame (onFrame); invisible players, spectators and players beyond the set range are never outlined.
 *
 * Fail-safe: outlines are drawn only while both mixins are known to work - the pipelines were rebuilt (pipelinesRebuilt == 2) and the
 * depth copy ran within the last second. If either stops (a game update moving the code), outlines switch themselves off instead of
 * showing through walls.
 *
 * While this is on, every outline is depth tested, including Glowing that the server gives (those keep their own colour). When the
 * outline image is not given the world's depth (this off), the depth test passes everywhere, so vanilla is unchanged.
 */
public final class PlayerOutlines {

	public static final int RED = 0xFF3B3B, PURPLE = 0xC040FF, YELLOW = 0xF0F020;

	/** How many of the two outline pipelines OutlinePipelineMixin rebuilt with a depth test (both = 2). */
	public static int pipelinesRebuilt = 0;
	private static long lastDepthCopyNanos = 0L;
	private static final long DEPTH_FRESH_NANOS = 1_000_000_000L;
	private static final int MAX_PLAYERS = 16;

	/** This client can't depth test outlines, so they stay off until the game restarts (they would show through walls). */
	private static boolean unsupported = false;

	public static boolean isUnsupported() {
		return unsupported;
	}

	private static Boolean lunar = null;

	/** Lunar Client names itself as the client brand ("lunarclient:v2..."). Its outline image has no depth, so outlines stay off there. */
	private static boolean onLunar() {
		if (lunar == null) lunar = String.valueOf(net.minecraft.client.ClientBrandRetriever.getClientModName()).toLowerCase(java.util.Locale.ROOT).contains("lunar");
		return lunar;
	}

	/** Why the setting is locked in the menu, or null when it can be used. */
	public static String lockedReason() {
		return onLunar() ? "Disabled on Lunar" : unsupported ? "Disabled" : null;
	}

	private static Settings settings;
	/** Entity ids of the players outlined this frame. */
	private static final Set<Integer> outlined = new HashSet<>();

	private PlayerOutlines() {}

	public static void init(Settings modSettings) {
		settings = modSettings;
	}

	private static boolean on() {
		return settings != null && settings.playerOutlines && !onLunar();
	}

	/** Whether outlines can be drawn safely right now (the setting, and both mixins working). */
	public static boolean active() {
		return on() && pipelinesRebuilt >= 2 && System.nanoTime() - lastDepthCopyNanos < DEPTH_FRESH_NANOS;
	}

	/** Minecraft.shouldEntityAppearGlowing: whether this entity gets our outline. */
	public static boolean outlines(Entity entity) {
		return active() && outlined.contains(entity.getId());
	}

	/** The outline colour (0xRRGGBB, never 0, which means "no outline" to the game). */
	public static int color() {
		int c = settings != null ? settings.playerOutlineColor & 0xFFFFFF : RED;
		return c == 0 ? 1 : c;
	}

	/**
	 * OutlineDepthMixin, once per frame right before entities are drawn: the world's depth into the outline image, so the outline is
	 * depth tested against the world. Only while the setting is on.
	 */
	public static void copyDepth() {
		if (!on() || unsupported || pipelinesRebuilt < 2) return;
		Minecraft client = Minecraft.getInstance();
		if (client.levelRenderer == null) return;
		RenderTarget outline = client.levelRenderer.entityOutlineTarget();
		RenderTarget main = com.example.gtmaddons.compat.Mc.mainRenderTarget(client);
		if (outline == null || main == null || outline.width != main.width || outline.height != main.height) return;
		// Lunar Client's outline image has no depth buffer (crash of 2026-12-18): without one the outline can't be hidden behind walls.
		if (outline.getDepthTexture() == null || main.getDepthTexture() == null) {
			unsupported = true;
			return;
		}
		try {
			outline.copyDepthFrom(main);
			lastDepthCopyNanos = System.nanoTime();
		} catch (RuntimeException e) {
			unsupported = true;
			org.slf4j.LoggerFactory.getLogger("gtmaddons").warn("GTMAddOns: player outlines are off, the depth copy failed: {}", e.toString());
		}
	}

	/** Every frame: which players are in line of sight and range (nearest MAX_PLAYERS). */
	public static void onFrame(Minecraft client) {
		outlined.clear();
		if (!on() || client.level == null || client.player == null) return;
		LocalPlayer me = client.player;
		Vec3 eye = me.getEyePosition();
		double range = settings.playerOutlineRange;
		java.util.List<Player> near = new java.util.ArrayList<>();
		for (Player other : client.level.players()) {
			if (other == me || other.isSpectator() || !other.isAlive() || other.isInvisible()) continue;
			if (other.distanceTo(me) <= range) near.add(other);
		}
		near.sort((a, b) -> Double.compare(a.distanceToSqr(me), b.distanceToSqr(me)));
		for (int i = 0; i < near.size() && i < MAX_PLAYERS; i++) {
			Player other = near.get(i);
			Vec3 feet = other.position().add(0, 0.1, 0);
			if (clear(client, me, eye, other.getEyePosition()) || clear(client, me, eye, other.getBoundingBox().getCenter()) || clear(client, me, eye, feet)) {
				outlined.add(other.getId());
			}
		}
	}

	private static boolean clear(Minecraft client, LocalPlayer me, Vec3 from, Vec3 to) {
		return client.level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, me)).getType() == HitResult.Type.MISS;
	}
}
