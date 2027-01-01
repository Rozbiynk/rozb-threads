# rozb-threads

*Русская версия — [README.ru.md](README.ru.md). Complete feature, config, command, and JVM flag reference — [docs/REFERENCE.md](docs/REFERENCE.md).*

rozb-threads is a server-side Fabric mod for Minecraft 26.3 and 26.2. It splits the world into squares of 8×8 chunks
(areas) and ticks mobs, items, vehicles, natural spawning and random ticks of different areas at the same time on
several CPU cores. Everything that touches the world as a whole (commands, scoreboards, blocks and redstone, players)
is still done by the main thread, and the world tick finishes together, as in vanilla. Game rules do not change: the
mod changes not *what* is computed but *who* computes it and *when*. A player-facing explanation (in Russian) is at
<https://threads.rozb.pw> (GitHub Pages mirror: <https://rozbiynk.github.io/rozb-threads/>).

The mod is work in progress. It has been running in production on three Fabric 26.3 servers with different modpacks
(over 1,000 combined server-hours, over 700 hours with online players, up to 28 concurrent players), with zero
parallel-phase crashes, timeouts, or stage fallbacks since 0.1.20. By default everything that gave a speed-up in our
measurements is enabled; what did not, or has not been measured yet, is disabled. Your mod set is different: **make a
backup of the world before the first start**, and if something goes wrong, any part can be switched off with a single
config key (see below).

Log messages and the `/threads` status output are in Russian.

## Requirements

| | |
|---|---|
| Game | Minecraft **26.3** or **26.2**, dedicated server only (clients do not need the mod). Each version has its own jar |
| Loader | Fabric Loader 0.19.3 or newer, Java 25 or newer |
| Required | Fabric API 0.154.2 or newer |
| Recommended | VMP (Very Many Players) — verified against `0.2.0+beta.7.238` (26.3) and `0.2.0+beta.7.236` (26.2); other VMP builds are accepted automatically with a `WARN` if all required classes, methods and mixins match. Without VMP the tracker phase stays off. Tested together with Lithium, C2ME, ServerCore, Carpet, ScalableLux |
| Hardware | Gains start at 3 CPU threads, 4 or more is better; no gain on 2. Needs more memory than without the mod: with 85 players a 10 GB heap already causes long GC pauses, 12 GB or more is better |

The more cores and the more spread out the players, the bigger the gain: up to 120 network bots in a pregenerated
`r = 10,000` world on 8 vCPU (`view-distance=12`, `simulation-distance=6`) the mod keeps 20 TPS where a single thread
no longer does. When all players stand in one place there is little to parallelise.

### Incompatible mods

The mod checks for these at startup: the conflicting parts are not enabled, the server still starts, and the reason
is a single `WARN` line in the log and a line in `/threads`.

| Mod | What rozb-threads does |
|---|---|
| **Async** | Areas (stage 2) and the tracker phase are not enabled: both mods take over the same parts of the tick. The caches work. Use one or the other |
| **Fabrolia** | A mod of the same kind (ticks entities, spawning and the tracker by its own regions). Nothing that hooks into the tick is enabled: stages 1 and 2, the spawn state cache, the spread autosave. Not tested together; use one or the other |
| **Moonrise** | Stage 2 is not enabled (Moonrise rewrites the chunk system). Moonrise itself is incompatible with C2ME and VMP |
| **fabric-per-player-spawns** | Compatible. Separate counters track each player, and reusing a spawn state resets those counters. |

Known thread-safety problems of other mods that rozb-threads works around itself: Alternate Current, Lithium,
lazy-ai, Ledger, VMP, Carpet counters (`/spawn tracking`, `/profile`, `hopperCounters` and similar — while they are
active, areas run on one thread). Mods we have not seen behave like this in stage 2: their Fabric API event handlers
are called under one shared lock, one thread at a time, while their mixins into the tick code run in area threads as
they are. That is exactly what the steps below check.

## Installation

1. Stop the server and back up the world.
2. Download the jar for your Minecraft version from [Releases](https://github.com/Rozbiynk/rozb-threads/releases) and
   put it into `mods/` next to Fabric API: `rozb-threads-<version>.jar` for 26.3 or `rozb-threads-<version>+26.2.jar`
   for 26.2. The server will refuse to start with a jar built for the other version.
3. Start the server. The mod creates `config/rozb_threads/config.json` with the defaults (below) and enables everything
   tested, including stage 2. To start more carefully, put a file with a single line
   `{"stages": {"entities": false}}` there before the first start; everything else takes the defaults. The mod logs a
   line `rozb-threads … загружен` ("loaded"). **Debug reporting is off by default**: the mod makes no network requests
   unless you explicitly enable `debugReport` (see below).
4. Check the log for `rozb-threads` lines with `WARN` and `ERROR`: "миксин не применился" (mixin not applied),
   "Несовместимый мод" (incompatible mod), "не включён" (not enabled). Each such line means the corresponding part is
   switched off and the server works as without it.
5. In game, as an operator: `/threads` — what is enabled, phase timings for the last minute, the violation counter.

## Default configuration

`config/rozb_threads/config.json` is read only at startup; restart after editing. The mod creates it on first start
with all keys. A missing key takes the default, so the file may contain only what you change. A broken file does not
crash the server: an invalid value is replaced by the default with a `WARN` line in the log; if the file cannot be read
at all, the mod runs with the defaults. The mod never overwrites an existing `config.json`.

| Key | Default | Meaning |
|---|---|---|
| `statsOnly` | `false` | "statistics only" mode: the mod changes nothing in the game — all other keys (stages, caches, speed-ups, fixes, spread autosave) are treated as off and no mod mixins are applied. Tick measurement and `debugReport` (unless disabled) remain active. For measuring "before" — see below |
| `stages.cheap.createStateCache` | `true` | the natural spawn state is computed every 2 ticks (`createStateCachePeriodTicks`) instead of every tick; no threads |
| `stages.cheap.axiomPermCache` | `true` | Axiom permissions of a player are cached for 1 s; does nothing without Axiom |
| `stages.cheap.invRestoreCache` | `true` | skips unchanged `invrestore` saves, caches encoded snapshot NBT tags, and writes GZIP off the main thread; does nothing without `invrestore` |
| `stages.cheap.ledgerFastLog` | `true` | caches `BlockState` property NBT, short-circuits `ledger.toml` blacklists before NBT serialization, and tunes built-in SQLite PRAGMAs; does nothing without `ledger` |
| `stages.tracker` | `true` | the entity tracker phase (who sees whom) on several threads, `compute` mode (`trackerMode`): packets are sent from the main thread in the original order. VMP only; without VMP it stays off |
| `trackerPool` | `true` | tracker ticks also run in the pool |
| `stages.entities` | `true` | stage 2: entities and chunks by areas — the main speed-up |
| `areaChunkCache`, `fastLayouts`, `spawnCapSkip` | `true` | Worker chunk cache, reuse of chunk layouts and their scheduling order, and spawn checks. Only `spawnCapSkip` requires VMP. |
| `globalMobCap` | `false` | optional world-wide vanilla mob cap on top of per-area and per-player caps: keeps total entity counts at vanilla levels (useful with tight heaps), at the cost of large mob farms suppressing spawns elsewhere as in vanilla |
| `autosave.spread`, `autosave.spreadSeconds`, `autosave.spreadEntities`, `autosave.spreadPlayers`, `autosave.asyncFiles` | `true`, `30`, `true`, `true`, `true` | spread autosave: every 5 minutes changed block chunks, entity chunks (`spreadEntities`), and online player files (`spreadPlayers`) are written evenly over 30 seconds instead of in one tick, while GZIP compression and `fsync` of player `<uuid>.dat` and world `level.dat` writes (`asyncFiles`, works even when `spread` is off and is safe alongside other mods' `PlayerDataStorage` hooks) run on a bounded background I/O thread with barriers before loads, `/save-all`, and shutdown (`/save-all`, player disconnect, chunk unload, and graceful stop still save immediately). Removes the autosave tick spike; the cost (also noted in `autosave._note` in the config) is a window of possible data loss on an unexpected crash that is longer by those 30 seconds |
| `fixes.vmpGhostViewers` | `true` | VMP fix: a player who left the world is removed from all entity trackers. VMP only |
| `fixes.vmpTicketLevels` | `true` | VMP + C2ME fix: skips unchanged ticket level updates before C2ME |
| `areaSizeChunks` | `8` | side of an area in chunks |
| `poolThreads` | `0` | pool size from the number of CPU threads: three quarters |
| `violationMode` | `soft` | a violation of area rules is counted and logged; `strict` (throw an exception) is for testing only |
| `mainThreadEntities`, `markedMods` | empty | see below |
| `stages.blocks` | `false` | stage 3 (blocks and redstone on threads) was cancelled: blocks stay on the main thread, the key has no effect |
| `areaOrderByTime` | `false` | area order by last tick time: experimental |
| `verboseLogs` | `false` | verbose logging: by default only a single startup summary, mode switches, and `WARN`/`ERROR` go to the console (live summaries remain available in `/threads`); `true` (or `-Drozb.threads.verboseLogs=true`) restores detailed startup lines and periodic phase/autosave reports to the console |
| `fixes.vmpFarSync` | `false` | position resync for entities outside the simulation distance: experimental |
| `debugReport.enabled` | `false` | opt-in anonymous debug reporting every 5 minutes; off by default — makes no network requests unless set to `true` (see below) |
| `debugReport.serverName` | empty (auto `.instance-id`) | name used to tell your server apart when enabled; if omitted, an anonymous `auto-xxxxxxxx` id is stored in `config/rozb_threads/.instance-id` |
| `debugReport.slowTickMillis`, `debugReport.slowAutosaveMillis` | `500`, `2000` | a main-thread tick (or an autosave tick) longer than this is reported with the main-thread stack and the stacks of busy area workers; 200–60000 |
| `debugReport.spoolMaxMegabytes`, `debugReport.spoolMaxDays` | `32`, `7` | reserved (not implemented yet; failed batches stay in the in-memory buffer) |
| `debugReport.endpoint`, `debugReport.periodSeconds` | `https://threads.rozb.pw/api/report`, `300` | collector address and interval in seconds |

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

## Debug reporting (`debugReport`)

This mode lets the developer see how the mod behaves on real servers. **It is off by default (opt-in)**: unless you
enable it, the mod makes no network requests at all (including in `statsOnly` mode).

**To enable it**, add this to `config/rozb_threads/config.json` and restart the server:

```json
"debugReport": {"enabled": true}
```

- **What is sent:** every 5 minutes (configurable from 60 to 3600 s via `periodSeconds`), one batch with tick and phase
  timings, counts of areas, entities and online players (number only), violations, failures with stack traces (messages
  are scrubbed of quoted strings, UUIDs, IP addresses and multi-digit numbers), versions of Minecraft, mods, Fabric and
  Java, OS and CPU architecture, CPU count and max heap, JVM flags (except flags containing `pass`, `token`, `key`,
  `secret`, `auth`, `cred`; file paths in flags are replaced with `<path>`, e.g. `-javaagent:<path>`,
  `-Xlog:gc*:file=<path>:time`), the mod config and server brand (`fabric`, etc.). Failures are sent immediately.
  `includeProfile` is reserved: no profiler data is collected or sent.
- **Not sent:** player names, UUIDs, IP addresses, MOTD, hostname, chat, commands, coordinates (places are given only
  as an area index) and world contents.
- **`serverName`:** how your server is told apart. If omitted while enabled, the mod generates an anonymous `auto-`
  plus 8 random hex characters (not derived from the hostname, IP or anything about the server) and saves it to a
  separate file `config/rozb_threads/.instance-id` so your `config.json` is never modified. A custom name can use Latin
  letters, digits, `_`, `.`, `-`, up to 40 characters; there is no key or password.
- **`endpoint`:** defaults to `https://threads.rozb.pw/api/report`; mirror: `https://eu-threads.rozb.pw/api/report`
  (proxied through Cloudflare, see <https://www.cloudflare.com/privacypolicy/>).
  Only `https://` is accepted (`http://` only to localhost). You can point it at your own collector.
- **Deletion requests:** there is currently no automatic expiry; open an issue at
  <https://github.com/Rozbiynk/rozb-threads/issues> with your `serverName` to request deletion of your server's reports.
- Sending runs on its own thread; the tick never waits for it. At startup the log gets one `INFO` line
  "Отладочная отправка включена…" ("debug reporting enabled") with the address, name and how to turn it off, and
  `/threads` shows its status.

## Measuring "before" and "after" (`statsOnly`)

To compare your server before and after enabling rozb-threads, install the mod with `statsOnly` and `debugReport`
enabled, play normally for a week, then remove `statsOnly`:

```json
{
  "statsOnly": true,
  "debugReport": {
    "enabled": true,
    "serverName": "your-server-name"
  }
}
```

You may omit `serverName` — the mod will generate an anonymous `auto-…` id in `config/rozb_threads/.instance-id`.

- With `"statsOnly": true` the mod **changes nothing in the game**: no mixins, no tick threads, no caches, no fixes;
  all other config keys are ignored (you can leave them as they are). Tick timings are measured via Fabric API events.
  `/threads` shows "Режим: только статистика" ("Mode: statistics only").
- Two things declared in `fabric.mod.json` are read by Fabric Loader before the config and do not depend on `statsOnly`:
  when Lithium is installed, its `mixin.alloc.chunk_random` option is disabled (does not affect gameplay, tick time
  difference is within noise), and the access widener opens a few game fields for reading.
- `statsOnly` does not affect `debugReport`: `"debugReport": {"enabled": false}` turns reporting off here as well.
- Batches contain the same tick metrics as with the mod enabled (median, p95, p99 and max tick time, entity and player
  counts), without phase or area breakdowns, and carry `"statsOnly": true` in their static info.
- Afterwards, remove `"statsOnly": true` (or set it to `false`) and restart: the mod enables everything with the
  defaults, keeping the same `serverName` so "after" measurements go under the same server.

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
- **TNT and Carpet counter ordering:** areas affected by `PrimedTnt` are promoted whole onto the main thread in vanilla order (`AreaTntOrder`), and active Carpet / Carpet TIS Addition counters or loggers execute entities via original main-thread FIFO iteration (`MAIN_FIFO`).

Farms and contraptions produce the same results as in vanilla: this is checked with reference builds (item sorter,
observer clocks, furnaces, mob farm and others) with and without the mod.

## Building

Both Minecraft 26.3 (root project) and Minecraft 26.2 (`:mc-26.2`) are built from the same `src/` tree; the 26.2
variant runs the sources and access widener through `preprocess.gradle` (`mc.gradle`).

```sh
./gradlew build
```

Requires JDK 25 or newer. The jars are written to:

- `build/libs/rozb-threads-<version>.jar` — Minecraft 26.3
- `mc/26.2/build/libs/rozb-threads-<version>+26.2.jar` — Minecraft 26.2

Both variants run the full unit test suite, including `MixinTargetsTest`, which verifies every mixin target against the
bytecode of that Minecraft version and its VMP version. Compile-only dependencies (VMP, LuckPerms API) are fetched from
the Modrinth Maven and Maven Central and are not bundled.

## License

rozb-threads is licensed under the GNU General Public License v3.0 or later (`GPL-3.0-or-later`), see
[LICENSE](LICENSE). Parts of the tracker phase are adapted from VMP (MIT); see [NOTICE](NOTICE) for third-party
notices and acknowledgements.
