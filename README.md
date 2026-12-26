# GTMAddOns

A client-side [Fabric](https://fabricmc.net/) mod for the **GTM** Minecraft
server: swap timing, gun and melee tracking, ratings, a leaderboard and a set of
HUD helpers, with player stats shared between everyone who uses it.

> **Open beta.** Expect issues. Bug reports and suggestions are welcome as
> issues.

## Features

- **Leaderboards**, ranked based on calculated ratings given to users based on their GTM fights!
- **Stats**, you can see many GTM PvP stats such as session KD and more.
- **Improvement tools**, many tools to help you see how your preforming in specific areas of GTM like wingsuit swapping.
- **Quality of life mods**, mods to help visuals like recipe book showing in your inventory.

## Install

You need Minecraft **1.21.11**, [Fabric Loader](https://fabricmc.net/use/) 0.18
or newer, [Fabric API](https://modrinth.com/mod/fabric-api) and Java 21.

1. Download `gtmaddons-<version>.jar` from this repository's **Releases** page.
2. Put it in your `mods` folder next to Fabric API. On Lunar Client that is the
   `mods/fabric-1.21.11` folder of your Fabric 1.21 profile.
3. Start the game and type `/gao`.

## Not affiliated

This is an unofficial community project. It is not affiliated with or endorsed
by GTM, Mojang or Microsoft, or Lunar Client. Check the server's own rules
before using any client mod on it.

## Data collection

**This mod uploads your fight stats.** Stats are only recorded during
fights: from GTM's combat tag starting ("You are now in combat!") until
you get a kill (`[GTM] You killed X!`) or die. A death is caught from
GTM's **WASTED** title (it only shows when you die, and its subtitle names
the killer), with the chat messages (`<you> was killed by X!`,
`was murdered by`, `was shanked by`, `took a trip through an oven`,
`got his ass kicked by`) and actually dying as backups. If the tag ends without either, that fight is thrown
away. After a kill while you're still tagged, the next fight starts right
away.

When a fight ends, the mod sends the following to the GTMAddOns stats
server, tied to your Minecraft username and UUID:

- whether it was a kill or a death, who it was against, and when it
  started and ended
- each swap's result (success / failed / canceled), plus the timings and
  mouse-movement measurements listed under Debug mode
- totals per gun name: shots fired, hits, headshots and kills, plus for
  movement guns your average and best speed right after a shot
- melee combo totals
- how you moved, aimed and clicked during the fight, as totals: movement
  keys, mouse turning, how close your crosshair was to your melee target,
  clicks per second, the time between clicks and how long each is held,
  and whether clicks came from the mouse or a held keyboard key
- numbers that tell a person's input from a program's: how far your melee
  targets were when you swung, attacks without a click or with the
  crosshair off the target, and turning your mouse didn't make
- how you aimed guns, as totals: how close your crosshair was to players in
  view and at each shot, how far you turned before shooting and how long
  you took to pull the trigger
- the gear seen on your opponent and the kind of PvP they were in
- extra tracking: numbers per fight from tracking rules the stats server
  sends (for example how long after a melee hit your cooldown clears).
  The rules are data, not code, and only produce counts and times from
  game events the mod already sees; message text is never sent. This is
  always on. It includes your ping, and how often your crosshair was on
  players hidden behind blocks compared with players in view (counts
  only, not who they were)

The server keeps each player's **last 500 fights of each kind of PvP**;
older ones are deleted as new ones come in. The menus show stats over the
last 25, 50, 100, 250 or 500 of them.

To prove your identity, the mod signs a one-time code with
the key Mojang gives your account for secure chat. Your login and
access token are never sent anywhere.

**Everyone who uses the mod can see everyone's stats**, including your
username, in-game under Player Stats in the `/gao` menu, and general data.

## Requirements

- JDK 21
- Gradle (or just use an IDE with the Fabric plugin — see below)
- Minecraft 1.21.11, Fabric Loader, Fabric API

## Building

```
cd swapinfo
gradle wrapper --gradle-version 8.10   # one-time, if you don't already have a wrapper
./gradlew build
```

The built jar will be in `build/libs/gtmaddons-1.0.0.jar`.

**Easier option:** open the `swapinfo/` folder in IntelliJ IDEA with the
"Minecraft Development" (Fabric) plugin installed, let it import the Gradle
project, then use the Gradle `build` task from the sidebar. This avoids
needing to hand-set up the wrapper.

## Installing

Drop the built jar into your `.minecraft/mods` folder alongside Fabric API.
Since Lunar Client runs a Fabric-compatible mod loader, a standard Fabric
mod placed in the right mods folder for your Lunar profile should load the
same way it would in vanilla Fabric — check Lunar's mod-loading docs if it
doesn't pick it up automatically.

## Version notes

`gradle.properties` pins `minecraft_version`, `loader_version`, and
`fabric_version`; the code is written against Mojang's official names
(`loom.officialMojangMappings()`). If Gradle fails to resolve a dependency,
check https://fabricmc.net/develop for the versions recommended for
Minecraft 1.21.11 and update `gradle.properties` to match.

The source is in two folders: `src/main/java` is the mod itself, and
`src/version/java` holds what depends on the game version (the `compat`
package, a few mixins and the trajectory lines).

## Customizing

- Change the corner position: edit the `6, 6` coordinates in
  `onHudRender`.
- Change how long the "Last Swap" readout lingers: edit
  `RESULT_DISPLAY_MS`.
- Also time chest/container screens, not just your own inventory: change
  the `instanceof AbstractInventoryScreen<?>` check in `onClientTick` to
  `instanceof HandledScreen<?>` (add the import).

## License

Copyright (C) 2026 Chuck015. This mod is free software, licensed under the
GNU General Public License v3.0 (see `LICENSE`): you may use, modify and
share it, and anything you distribute that is built from it must be shared
under the same license, with its source. It comes with no warranty.
