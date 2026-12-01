# rozb-threads

*Русская версия — [README.ru.md](README.ru.md).*

rozb-threads is a server-side Fabric mod for Minecraft 26.3. It splits the world into squares of 8×8 chunks (areas)
and ticks mobs, items, vehicles, natural spawning and random ticks of different areas at the same time on several CPU
cores. Everything that touches the world as a whole (commands, scoreboards, blocks and redstone, players) is still done
by the main thread, and the world tick finishes together, as in vanilla. Game rules do not change: the mod changes not
*what* is computed but *who* computes it and *when*. A player-facing explanation (in Russian) is at
<https://threads.rozb.pw>.

The mod is work in progress. It has been running on a production server since late November 2026, with parallel
stages since 27 November 2026, but with one particular mod set. By default everything that gave a speed-up in our
measurements is enabled; what did not, or has not been measured yet, is disabled. Your mod set is different: **make a
backup of the world before the first start**, and if something goes wrong, any part can be switched off with a single
config key (see below).

Log messages and the `/threads` status output are in Russian.

## Requirements

| | |
|---|---|
| Game | Minecraft **26.3**, dedicated server only (clients do not need the mod) |
| Loader | Fabric Loader 0.19.3 or newer, Java 25 or newer |
| Required | Fabric API 0.154.2 or newer |
| Recommended | VMP (Very Many Players): without it the tracker phase is not enabled. Tested together with Lithium, C2ME, ServerCore, Carpet, ScalableLux |
| Hardware | Gains start at 3 CPU threads, 4 or more is better; no gain on 2. Needs more memory than without the mod: with 85 players a 10 GB heap already causes long GC pauses, 12 GB or more is better |

The more cores and the more spread out the players, the bigger the gain: with 90 bots scattered over the world the
mod keeps 20 TPS where a single thread no longer does. When all players stand in one place there is little to
parallelise.

### Incompatible mods

The mod checks for these at startup: the conflicting parts are not enabled, the server still starts, and the reason
is a single `WARN` line in the log and a line in `/threads`.

| Mod | What rozb-threads does |
|---|---|
| **Async** | Areas (stage 2) and the tracker phase are not enabled: both mods take over the same parts of the tick. The caches work. Use one or the other |
| **Fabrolia** | A mod of the same kind (ticks entities, spawning and the tracker by its own regions). Nothing that hooks into the tick is enabled: stages 1 and 2, the spawn state cache, the spread autosave. Not tested together; use one or the other |
| **Moonrise** | Stage 2 is not enabled (Moonrise rewrites the chunk system). Moonrise itself is incompatible with C2ME and VMP |
| **fabric-per-player-spawns** | Stage 2 and the spawn state cache are not enabled: with stage 2 it crashes in an area thread, with the cache its counters double |

Known thread-safety problems of other mods that rozb-threads works around itself: Alternate Current, Lithium,
lazy-ai, Ledger, VMP, Carpet counters (`/spawn tracking`, `/profile`, `hopperCounters` and similar — while they are
active, areas run on one thread). Mods we have not seen behave like this in stage 2: their Fabric API event handlers
are called under one shared lock, one thread at a time, while their mixins into the tick code run in area threads as
they are. That is exactly what the steps below check.

## Installation

1. Stop the server and back up the world.
2. Put `rozb-threads-<version>.jar` into `mods/` next to Fabric API.
3. Start the server. The mod creates `config/rozb_threads/config.json` with the defaults (below) and enables everything
   tested, including stage 2. To start more carefully, put a file with a single line
   `{"stages": {"entities": false}}` there before the first start; everything else takes the defaults. The mod logs a
   line `rozb-threads … загружен` ("loaded").
4. Check the log for `rozb-threads` lines with `WARN` and `ERROR`: "миксин не применился" (mixin not applied),
   "Несовместимый мод" (incompatible mod), "не включён" (not enabled). Each such line means the corresponding part is
   switched off and the server works as without it.
5. In game, as an operator: `/threads` — what is enabled, phase timings for the last minute, the violation counter.

## Default configuration

`config/rozb_threads/config.json` is read only at startup; restart after editing. The mod creates it on first start
with all keys. A missing key takes the default, so the file may contain only what you change. A broken file does not
crash the server: an invalid value is replaced by the default with a `WARN` line in the log; if the file cannot be read
at all, the mod runs with the defaults. The mod never overwrites your file.

| Key | Default | Meaning |
|---|---|---|
| `stages.cheap.createStateCache` | `true` | the natural spawn state is computed every 2 ticks (`createStateCachePeriodTicks`) instead of every tick; no threads |
| `stages.cheap.axiomPermCache` | `true` | Axiom permissions of a player are cached for 1 s; does nothing without Axiom |
| `stages.tracker` | `true` | the entity tracker phase (who sees whom) on several threads, `compute` mode (`trackerMode`): packets are sent from the main thread in the original order. VMP only; without VMP it stays off |
| `trackerPool` | `true` | tracker ticks also run in the pool |
| `stages.entities` | `true` | stage 2: entities and chunks by areas — the main speed-up |
| `areaChunkCache`, `fastLayouts`, `spawnCapSkip` | `true` | stage 2 speed-ups (about 5 ms of tick with 90 players in our measurements); `spawnCapSkip` works only with VMP |
| `autosave.spread`, `autosave.spreadSeconds` | `true`, `30` | spread autosave: every 5 minutes the changed chunks are written evenly over 30 seconds instead of in one tick. Removes the autosave tick spike; the cost is a window of possible block loss on a crash that is longer by those 30 seconds |
| `fixes.vmpGhostViewers` | `true` | VMP fix: a player who left the world is removed from all entity trackers. VMP only |
| `areaSizeChunks` | `8` | side of an area in chunks |
| `poolThreads` | `0` | pool size from the number of CPU threads: three quarters |
| `violationMode` | `soft` | a violation of area rules is counted and logged; `strict` (throw an exception) is for testing only |
| `mainThreadEntities`, `markedMods` | empty | see below |
| `stages.blocks` | `false` | stage 3, not implemented |
| `spawnInEntities` | `false` | spawning in the entity phase: measured worse |
| `areaOrderByTime` | `false` | area order by last tick time: not measured yet |
| `fixes.vmpFarSync` | `false` | position resync for entities outside the simulation distance: experimental |
| `debugReport` | absent | the debug report mode is off, the mod makes no network requests (see below) |

With an incompatible mod installed (table above) the conflicting parts are not enabled even if the config says `true`.

**Pool size on hosted servers.** The default pool is three quarters of the CPU threads Java sees. Usually Java sees
what your plan gives, but on some hosts it sees all threads of the machine, and the pool comes out too large. If
`/threads` shows a pool larger than three quarters of your plan's vCPU count, set it yourself: `"poolThreads": 3` for
4–5 vCPU, `4` for 6 vCPU, `6` for 8 vCPU.

## What to watch and what to switch off

After the first start — a day or two of normal play, the log and `/threads`:

- in `/threads`, the lines about the area phase (stage 2.2) and about Fabric API event listeners: how many handlers of
  other mods run under the shared lock and how long they hold it;
- in the log — violations and `ERROR` lines from `rozb-threads`. If a phase fails, the main thread finishes the tick,
  the stage is switched off until restart, and the world is saved.

If something is wrong with your mod set, switch parts off one by one, starting with stage 2: it runs other mods' code
on several threads, the rest hardly does.

```json
"stages": {"entities": false}
```

Any key from the table is switched off the same way: `"autosave": {"spread": false}`, `"trackerPool": false` and so on.

**Your own mods without the shared lock.** If you are sure that the event handlers of some mod can be called from
several threads at once (for example, you are its author), add its id (the `id` field of its `fabric.mod.json`) to
`markedMods` — then it stops taking the shared lock. An unknown id is reported in the log. If in doubt, do not add it.

**An entity only on the main thread.** If some entity type of another mod behaves oddly, add it to
`mainThreadEntities` (`"modid:entity"`): it will tick on the main thread, as without the mod.

## Debug report mode (optional, off by default)

This mode lets the developer see how the mod behaves on your server. **It is disabled by default**; without it the
mod makes no network requests at all. It is enabled by a config section and a restart:

```json
"debugReport": {
  "enabled": true,
  "serverName": "your-server-name",
  "endpoint": "https://threads.rozb.pw/api/report",
  "periodSeconds": 300,
  "includeProfile": false
}
```

- `serverName` — any name of Latin letters, digits, `_`, `.`, `-`, up to 40 characters; it is how your server is told
  apart. Without a name the mode stays off. There is no key or password.
- `endpoint` — where to send. The default is the developer's collector `https://threads.rozb.pw/api/report`; a mirror
  is `https://eu-threads.rozb.pw/api/report`. Only `https://` is accepted (`http://` only to localhost). You can point
  it at your own collector.
- `periodSeconds` — 60 to 3600, default 300. `includeProfile` is reserved: no profiler data is collected or sent.
- Every period one batch is sent: tick and phase timings, numbers of areas and entities, violations, failures with
  stack traces, versions of the game, mods and Java, the mod config, CPU count and max heap, JVM flags (except flags
  containing `pass`, `token`, `key`, `secret`, `auth`, `cred`), server brand and MOTD. Failures are sent immediately.
  **Not sent:** player names, UUIDs, IP addresses, chat, commands, coordinates (places are given only as an area index)
  and world contents. Exception messages are scrubbed: quoted strings, UUIDs, IP addresses and multi-digit numbers are replaced.
- Sending runs on its own thread; the tick never waits for it. When enabled, the log gets one `WARN` line
  "Отладочный режим включён…" ("debug mode enabled") with the name, period and address.

## Rollback

- **Switch a part off:** set its key to `false` and restart. A disabled stage has no hooks in the game at all (except
  the stage 0 caches, which only check a flag).
- **Remove the mod:** stop the server and delete the jar. The mod stores no data in the world; the world opens without
  it as usual. The `config/rozb_threads/` folder can be deleted.
- If something broke in your builds after enabling a stage, restore the backup and report the problem with the log.

## Differences from vanilla

- **Mob cap per area.** With stage 2 every area has its own monster cap; the per-player cap is vanilla. A large farm
  no longer eats the cap of the whole world: monsters appear near bases at night again, about a third more in total.
- **One-tick shifts** in rare contraptions across an area border (a piston triggered by a crop growing next to it fires
  a tick later). Players, arrows and items tick after the other entities rather than interleaved with them.
- **Far-reaching things happen at the barrier:** an explorer map from a chest, a dolphin looking for treasure, large
  explosions near an area edge are computed by the main thread at the end of the phase.
- **Limits:** mob follow range (`follow_range`) is at most 120 blocks, spawner range (`SpawnRange`) at most 80, even if a
  command or NBT sets more.
- **Spawn state cache:** mob counters for spawning are updated every 2 ticks.

Farms and contraptions produce the same results as in vanilla: this is checked with reference builds (item sorter,
observer clocks, furnaces, mob farm and others) with and without the mod.

## Building

```sh
./gradlew build
```

Requires JDK 25 or newer. The jar is written to `build/libs/`. Compile-only dependencies (VMP, LuckPerms API) are
fetched from the Modrinth Maven and Maven Central and are not bundled.

## License

rozb-threads is licensed under the GNU General Public License v3.0 or later (`GPL-3.0-or-later`), see
[LICENSE](LICENSE). Parts of the tracker phase are adapted from VMP (MIT); see [NOTICE](NOTICE) for third-party
notices and acknowledgements.
