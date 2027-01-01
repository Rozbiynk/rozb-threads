# rozb-threads Reference

*Русская версия — [REFERENCE.ru.md](REFERENCE.ru.md). Back to overview and installation — [README.md](../README.md).*

Complete reference for all features, safety guards, execution modes, `config/rozb_threads/config.json` keys, admin commands, and JVM launch flags (`-Drozb.threads.*`). All defaults and bounds match release `1.1.0` for Minecraft **26.3** and **26.2** (Fabric, Java 25+).

---

## 1. Features and Subsystems

### 1.1. Stage 0 — Caches and Cheap Optimizations (`stages.cheap.*`)

Four independent modules with no dedicated tick threads (aside from background disk writes in `invRestoreCache`):

- **`createStateCache`** — caches `NaturalSpawner.createState` for `createStateCachePeriodTicks` ticks (default `2`, range `1..200`). Invalidated out of schedule when relevant world state changes; resets per-player counters when `fabric-per-player-spawns` is installed.
- **`axiomPermCache`** — caches `AxiomServer.calculatePermissions` for `1000` ms per player. Invalidated on join, disconnect, dimension change, and LuckPerms events (when installed). Without Axiom, `AxiomServerMixin` is not applied.
- **`invRestoreCache`** — for `invrestore` (`player-data-api`): skips unchanged player saves, holds a compressed snapshot NBT tag cache (up to `32 MiB`), and writes GZIP in the background with a drain barrier on shutdown. Inactive without `invrestore`.
- **`ledgerFastLog`** — for `ledger`: caches serialized `BlockState` property NBT, checks `ledger.toml` blacklists before costly NBT serialization, and configures built-in SQLite PRAGMAs (`synchronous=NORMAL`, `cache_size=8 MiB`, `busy_timeout=5000`). Inactive without `ledger`.

### 1.2. Stage 1 — Parallel Entity Tracker Phase (`stages.tracker`, `trackerMode`, `trackerPool`)

Runs on top of VMP's tracker (`NearbyEntityTracking`; verified against `0.2.0+beta.7.238+26.3` and `0.2.0+beta.7.236+26.2`). Without VMP, `.mixin.tracker.*` mixins are skipped and the stage stays off. If VMP has `use_optimized_entity_tracking=false`, the stage stays off as well.

- **Modes (`trackerMode`):**
  - `compute` (default) — computes player-tracker visibility on the `rozb-threads-tracker-*` pool; when `trackerPool: true`, zone/staging tracker ticks and step 0 also run on the pool. Packets are always sent from the main thread in VMP's original order.
  - `sequential` — runs VMP's original path without the pool, adding timing and invariant checks for benchmarking.
  - The legacy `full` mode has been removed; specifying `"full"` falls back to `compute` with a warning.
- **Parallel dispatch hysteresis (`TrackerDispatchGate`):** 75%..100%. A world switches to parallel mode when `prevPairs >= minPairs` (default `2000`, `-Drozb.threads.tracker.minPairs`) **or** when `poolStep0 && totalTracked >= step0From` (default `2048`, `-Drozb.threads.tracker.step0From`). It returns to serial VMP only below 75% of both thresholds.
- **Pool wake threshold (`poolTickStep`):** if total zone and staging tracker tick items are `< 256` (unless `minPairs <= 0` or tracker debug is active), the pool is not woken and the main thread ticks them directly in `replayPooled()` without `SendBuffer`.
- **VMP version check:** other VMP builds are accepted by default (with a `WARN`) when all classes, methods, and mixins match; pass `-Drozb.threads.tracker.strictVmpVersion=true` to require an exact version match.
- **Failure policy:** on exception or barrier timeout (`5000` ms default), the main thread finishes the tick, stops the pool, and disables stage 1 until restart.

### 1.3. Stage 2 — Parallel World Tick by Areas (`stages.entities`)

Splits each dimension in XZ into squares of `areaSizeChunks × areaSizeChunks` chunks (default `8×8` chunks = `128×128` blocks). Worker threads (`rozb-threads-area-*`) claim areas under an exclusive `3×3` area lock so adjacent squares never tick concurrently. Default pool size is `max(1, min(64, processors * 3 / 4))`.

#### Entities Kept on the Main Thread (`EntityClassRules` & `AreaEntities`)

After the area phase barrier, the main thread ticks:

- **By class:** `ServerPlayer`, `Projectile`, `MinecartCommandBlock`, `MinecartTNT`, non-standard `VehicleEntity` (excluding `AbstractMinecart` and `AbstractBoat`), `EnderDragon`, `EnderDragonPart`, `EndCrystal`, `FallingBlockEntity`, `Display` (and subclasses), and any `Entity` subclass outside `net.minecraft.*`.
- **By state:**
  - passengers (`getVehicle() != null`) and any vehicle carrying a `PrimedTnt` passenger (preserving explosion order);
  - entities with an active portal process (`portalProcess != null`);
  - `MinecartSpawner` with an absolute `Pos` in its spawn data;
  - `Vex` whose `boundOrigin` lies outside the `3×3` area lock;
  - entities listed in `mainThreadEntities`;
  - entities moving faster than the lock reserve per tick (`AreaSpeed.limit`, `80` blocks/tick per axis at area size `8`, accounting for attribute speed boost on mobs);
  - border-band entities (`3` blocks + per-tick travel, plus `2 × power + 1` for TNT): `ItemEntity`, `ExperienceOrb`, `AbstractMinecart`, `AbstractBoat`, `PrimedTnt`.

#### Vanilla TNT Tick Ordering (`AreaTntOrder`)

When any `PrimedTnt` is present, a transitive XZ closure of affected areas is computed before dispatching workers — accounting for velocity, blast power, `pushedOut` margin (`3` blocks), passengers, and incoming neighbors across a 2-ring scan:

- Conflicting areas are promoted whole onto the main thread and executed in original world-list FIFO order.
- Distant independent areas (including separate TNT contraptions) continue ticking in parallel.
- If an entity inside a TNT-bearing bucket is pushed out of its area mid-tick (`pushedOut`), the entire remaining tail of that bucket is deferred (`deferFrom`) to avoid explosion-order inversions.
- Unsafe parameters (non-finite coordinates/velocity, blast power outside `0..32`, or radius exceeding the area side) trigger a safe fallback of the entire tick to the main thread.
- When no `PrimedTnt` exists, the fast path performs zero allocations.

#### Serial Modes and Carpet Compatibility (`AreaSerial`, `AreaCarpet`)

Before each phase, the active mode is checked:

- `PARALLEL` — normal thread pool execution (with `AreaTntOrder` when TNT is present).
- `SERIAL_WORKER` — enabled via `-Drozb.threads.area.serial=true`: executes one area at a time on a worker thread (debugging).
- `MAIN_FIFO` — automatically activated whenever a Carpet or Carpet TIS Addition counter/logger is running (takes precedence over `SERIAL_WORKER`). Entities execute via vanilla sequential iteration on the main thread with no bucketing or barrier, ensuring exact vanilla ordering and no races.

Monitored triggers:
- **Carpet:** `/spawn tracking`, `hopperCounters`, `/profile`, `/track`, `/log pathfinding`, `/log explosions`, `/log tnt`, `/log projectiles`, `/log fallingBlocks`.
- **Carpet TIS Addition:** `/lifetime`, `microTiming`, `/log damage`, `/log item`, `/log xporb`, `/log movement`, `/log raid`, `/log turtleEgg`, `/log portalCreation`.

Mode switches are logged (`WARN` when falling back to single-threaded, `INFO` when returning to the pool) and broadcast to online players.

#### Area Speed-ups, Barriers, and Limits

- **`areaChunkCache`** — per-worker `64×64` chunk cache and direct read at `Level.getChunk` (bypassing C2ME's wrapper). Automatically disabled by `ForeignMixinGuards` if an untrusted foreign mixin modifies `getChunk`.
- **`fastLayouts`** — reuses the area chunk layout and scheduling order whenever loaded chunks and their order are unchanged.
- **`spawnCapSkip`** — skips spawn checks for categories whose per-player cap is already full (VMP only; disabled in serial mode).
- **`globalMobCap`** (default `false`) — enforces the vanilla world-wide mob cap on top of per-area and per-player caps.
- **`areaOrderByTime`** (default `false`, experimental) — schedules areas by previous-tick execution time (including `3×3` neighbors) rather than entity count.
- **Parallel mob counting (`MobCountPass`)** — counts mob categories during `createState` on the shared pool; works alongside Lithium via a `MethodHandle` bridge (automatically disables itself until restart on error or mismatch).
- **Flat `Brain` snapshot & sensor caches** — accelerate behavior selection and nearest-entity/item queries (auto-disabled by `ForeignMixinGuards` on foreign `Brain` mixins).
- **Barriers and safepoints** — far explosions, neighbor update chains near the lock edge, structure searches (explorer maps, dolphins), shulker player pushes, and missing-chunk loads run on the main thread.
- **Tracking guard (`ChunkMapTrackingGuard`)** — direct `ChunkMap.addEntity`/`removeEntity` calls from area workers are deferred to the barrier; calls from foreign off-thread callers (such as Netty IO) are cancelled and rescheduled onto the main thread via `server.execute(...)` (or dropped once stopped). Warnings are capped at `MAX_REPORTS = 8` per kind per run.
- **NBT/command clamping (`AreaRanges`)** — at area size `8`, `follow_range` is clamped to `120` blocks and spawner `SpawnRange` to `80` (logged once per type).

### 1.4. Third-Party Mod Fixes (`fixes.*`)

- **`fixes.vmpGhostViewers`** (default `true`) — removes a departing player (disconnect, death, dimension change) from every entity tracker's `seenBy` after VMP runs. Applied only when VMP is installed.
- **`fixes.vmpTicketLevels`** (default `true`) — for **VMP + C2ME**, rewrites C2ME's `fakeLevel()` stub (`Integer.MAX_VALUE - 1`) in `DistanceManager.tickTickets` to read C2ME's real managed level (`TheChunkSystem.vanillaIf$getManagedLevel(pos)`), restoring unchanged-ticket skipping before `vanillaIf$setLevel`. Includes a post-`MixinSquared` fallback pass. Applied only when both VMP and C2ME are installed.
- **`fixes.vmpFarSync`** (default `false`, experimental) — sends `sendChanges` with `needsSync` for entities outside simulation distance that still have viewers and drifted positions. Applied only when VMP is installed.

### 1.5. Foreign Mixin Observer (`ForeignMixinObserver`, `ForeignMixinGuards`)

Installed during mixin loading (skipped in `statsOnly` mode):

- Drops optional shortcut mixins prior to application if another mod `@Overwrite`s the same target method.
- Inspects resulting bytecode of critical classes: `NaturalSpawner`, `ServerChunkCache`, `Level`, `Brain`, `DistanceManager`, `NearbyEntityTracking`.
- Disables `AreaBrainMixin`'s flat snapshot if any foreign mixin touches `Brain`.
- Disables `AreaLevelChunkMixin`'s fast bypass if any untrusted foreign mixin (outside the built-in trusted package prefixes) touches `Level.getChunk` or `ServerChunkCache.getChunk`.
- Reports detections via `WARN` logs and `/threads`.

### 1.6. Autosave (`autosave.*`)

- **`spread`** (default `true`) — spreads scheduled autosaves of dirty chunks and POIs over `spreadSeconds` seconds (default `30`, range `1..240`).
- **`spreadEntities`** (default `true`) — spreads entity chunk saves (`PersistentEntitySectionManager`).
- **`spreadPlayers`** (default `true`) — spreads online player saves (`PlayerList`).
- **`asyncFiles`** (default `true`, works even with `spread: false`) — moves GZIP compression and atomic replacement of `<uuid>.dat` and `level.dat` onto a bounded background I/O thread with drain barriers before loads, `/save-all`, player disconnect, and shutdown. Falls back to synchronous writes on I/O failure until restart.
- `/save-all`, player disconnects, chunk unloads, and graceful shutdown still flush immediately. Trade-off (noted in `autosave._note`): crash data-loss window grows by `spreadSeconds` seconds.

### 1.7. Logging (`verboseLogs`)

Controlled through `ThreadsLog`:

- **Default (`verboseLogs: false`):** startup logs a single concise `INFO` summary line (`rozb-threads <version> загружен, конфиг ...; области ...; трекер ...; автосохранение ...; подробности: /threads`). Opt-in `debugReport` notice, `statsOnly` notice, `AreaSerial` mode switches, and real `WARN`/`ERROR` messages remain visible.
- Per-subsystem startup details, periodic 1200-tick area/chunk/cache reports (`AreaEntities`, `AreaChunks`), verification logs, and autosave finish messages go to `DEBUG`.
- Spurious `WARN`s for default-enabled `areaChunkCache`, absent optional VMP (`vmpGhostViewers`, `vmpFarSync`), and Sponge Mixin probes for optional `Axiom` / `VMP` (`AxiomServer`, `NearbyEntityTracking`) are silenced. Repeated errors in the 1 Hz status refresher `refreshSafely()` are capped at 3 warnings.
- **Restoring verbose `INFO` output:** set `"verboseLogs": true` in `config.json` or pass `-Drozb.threads.verboseLogs=true`. Live `/threads` output and `debugReport` collection are unchanged in both modes.

### 1.8. Debug Reporting (`debugReport`) and `statsOnly` Mode

- **`debugReport`** is **off by default** (`"enabled": false`, opt-in): no network requests are sent.
- When enabled, posts anonymous summary batches every `periodSeconds` seconds (and immediately on failure) to `endpoint` (`https://`, or `http://` on `127.0.0.1` / `localhost` / `[::1]` only): tick/phase timings, area/entity/player counts, violations, sanitized failure stacks, mod/JVM/OS versions, sanitized JVM flags (secret-like flags and paths redacted), config, and server brand. Player names, UUIDs, IPs, MOTD, hostname, chat, commands, and coordinates are never sent.
- Leaving `serverName` empty generates a random `auto-<8 hex>` ID stored in `config/rozb_threads/.instance-id` without touching `config.json`.
- Failed uploads remain in the in-memory ring buffer and retry on the next batch (`spoolMaxMegabytes` and `spoolMaxDays` are reserved keys; disk spooling is not implemented yet).
- **`statsOnly: true`** disables all mixins, stages, caches, fixes, and spread autosave; only Fabric API tick measurement (and `debugReport`, if enabled) runs. Two `fabric.mod.json` declarations still load before config: Lithium's `mixin.alloc.chunk_random: false` and the read-only access widener.

### 1.9. Automatic Compatibility and Conflicts

| Mod | Behavior |
|---|---|
| `async` | Disables stage 2 and tracker phase (same tick hooks); caches and autosave stay active |
| `fabrolia` | Disables stages 1 & 2, `createStateCache`, `autosave.spread`, and `autosave.asyncFiles` |
| `moonrise` | Disables stage 2 (Moonrise rewrites the chunk system) |
| `d2save` | Disables `autosave.asyncFiles`; `autosave.spread` stays active |
| `rozb_playersave` | Disables `autosave.asyncFiles`; `autosave.spread` stays active |
| `perplayerspawns` | Full compatibility: thread-safe counts and reset on reused `createState` |
| `collective` | Death-drop capture switched to `ThreadLocal` |
| `ledger` | `ledgerFastLog` plus synchronized copper golem target map (`LedgerGolemMap`) |
| `lazy_ai_pixelindiedev` | Wraps unsafe collision cache automatically (skipped on versions already using `ConcurrentHashMap`) |
| `lithium` | Compatible with parallel mob counting (`MobCountPass`), game events, and random ticks; `AreaBrainMixin` yields to Lithium |
| `vmp` | Enables stage 1, `spawnCapSkip`, `vmpGhostViewers` (and `vmpFarSync` when enabled) |
| `c2me` | Enables `fixes.vmpTicketLevels` (with VMP) and stage compatibility |
| `carpet` / `carpet-tis-addition` | Automatically switches to `MAIN_FIFO` while counters/loggers are active |
| `servercore`, `scalablelux`, `alternate-current` | Compatible with stages 1 and 2 |

---

## 2. `config/rozb_threads/config.json` Reference

Read once at startup; restart after editing. Missing file is created with defaults; missing keys use defaults silently; invalid values fall back to defaults with a `WARN`. Existing files are never overwritten.

| Key | Type / range | Default | Description |
|---|---|---|---|
| `statsOnly` | `boolean` | `false` | Measurement-only mode: no mixins; ignores all keys except `debugReport` (and `verboseLogs`) |
| `stages.cheap.createStateCache` | `boolean` | `true` | Cache `NaturalSpawner.createState` |
| `stages.cheap.axiomPermCache` | `boolean` | `true` | Cache Axiom permissions for `1000` ms |
| `stages.cheap.invRestoreCache` | `boolean` | `true` | NBT tag cache and background writes for `invrestore` |
| `stages.cheap.ledgerFastLog` | `boolean` | `true` | `BlockState` NBT cache, early blacklist, and SQLite PRAGMAs for `ledger` |
| `stages.tracker` | `boolean` | `true` | Stage 1: parallel entity tracker phase over VMP |
| `stages.entities` | `boolean` | `true` | Stage 2: parallel entity and chunk ticking by areas |
| `stages.blocks` | `boolean` | `false` | Stage 3 (cancelled): no effect; blocks stay on main thread |
| `areaSizeChunks` | `int` `1..64` | `8` | Area side length in chunks (`8` = `128×128` blocks) |
| `poolThreads` | `int` `0..64` | `0` | Pool size; `0` = auto (`max(1, min(64, processors * 3 / 4))`) |
| `violationMode` | `"soft"` \| `"strict"` | `"soft"` | `soft` logs and counts violations; `strict` crashes with report and enables area invariants (testing) |
| `createStateCachePeriodTicks` | `int` `1..200` | `2` | `NaturalSpawner.createState` recompute period in ticks |
| `mainThreadEntities` | `string[]` (max `1000`) | `[]` | Entity IDs (`modid:id`; bare names default to `minecraft:`) pinned to the main thread |
| `markedMods` | `string[]` (max `1000`) | `[]` | Mod IDs whose Fabric API listeners are allowed to run without the shared global lock |
| `trackerMode` | `"compute"` \| `"sequential"` | `"compute"` | Stage 1 mode (`"full"` was removed and maps to `"compute"` with a warning) |
| `trackerPool` | `boolean` | `true` | Run zone/staging tracker ticks and step 0 on the pool |
| `areaChunkCache` | `boolean` | `true` | Per-worker `64×64` chunk cache and `Level.getChunk` bypass |
| `fastLayouts` | `boolean` | `true` | Reuse area chunk layouts and scheduling order when unchanged |
| `spawnCapSkip` | `boolean` | `true` | Skip spawn checks when per-player cap is full (VMP only) |
| `globalMobCap` | `boolean` | `false` | Enforce vanilla world-wide mob cap on top of per-area caps |
| `areaOrderByTime` | `boolean` | `false` | Schedule areas by previous-tick time (experimental) |
| `verboseLogs` | `boolean` | `false` | Emit detailed startup and periodic summary logs at `INFO` instead of `DEBUG` |
| `fixes.vmpGhostViewers` | `boolean` | `true` | Remove departing players from all entity trackers (VMP only) |
| `fixes.vmpFarSync` | `boolean` | `false` | Resync entities outside simulation distance (experimental, VMP only) |
| `fixes.vmpTicketLevels` | `boolean` | `true` | Skip unchanged VMP → C2ME ticket level updates (VMP + C2ME only) |
| `autosave._note` | `string` | note | Informational note written to generated config (ignored by parser) |
| `autosave.spread` | `boolean` | `true` | Spread scheduled chunk and POI autosaves |
| `autosave.spreadSeconds` | `int` `1..240` | `30` | Spread duration in seconds |
| `autosave.spreadEntities` | `boolean` | `true` | Spread entity chunk autosaves |
| `autosave.spreadPlayers` | `boolean` | `true` | Spread online player data autosaves |
| `autosave.asyncFiles` | `boolean` | `true` | Background I/O thread for `<uuid>.dat` and `level.dat` (works even if `spread: false`) |
| `debugReport.enabled` | `boolean` | `false` | Enable opt-in anonymous telemetry |
| `debugReport.serverName` | `string` `[A-Za-z0-9_.-]{1,40}` | `""` (auto `.instance-id`) | Server label; empty/null generates `auto-xxxxxxxx` |
| `debugReport.endpoint` | `string` (≤200) | `https://threads.rozb.pw/api/report` | HTTPS collector (`http://` allowed only for loopback) |
| `debugReport.periodSeconds` | `int` `60..3600` | `300` | Batch upload interval in seconds (clamped) |
| `debugReport.spoolMaxMegabytes` | `int` `0..512` | `32` | Reserved (disk spool not implemented yet; accepted and preserved in config) |
| `debugReport.spoolMaxDays` | `int` `1..30` | `7` | Reserved (disk spool not implemented yet; accepted and preserved in config) |
| `debugReport.slowTickMillis` | `int` `200..60000` | `500` | Slow-tick threshold for stack capture, ms |
| `debugReport.slowAutosaveMillis` | `int` `200..60000` | `2000` | Slow-autosave threshold for stack capture, ms |
| `debugReport.includeProfile` | `boolean` | `false` | Reserved (no spark profile is collected or sent) |

Legacy keys silently ignored for backward compatibility: `fixes.asyncLockOrder`, `spawnInEntities`, `dryRun`.

---

## 3. Admin Commands

All commands require operator/admin permissions (`Permissions.COMMANDS_ADMIN`).

- **`/threads`** — prints live status:
  - version, stage toggles, incompatible-mod notes, stage 2 block reason;
  - latest 1200-tick entity/chunk area summaries and main-thread reason breakdown (plus area invariant counts in `strict` mode);
  - active `AreaSerial` fallback reason and unreadable Carpet flags;
  - area size, pool size, and violation count (placed before phase timers so RCON's 4096-char limit never truncates it);
  - counters for `createStateCache`, `axiomPermCache`, `invRestoreCache`, `ledgerFastLog`, `autosave.asyncFiles`;
  - stage 1 tracker status, pooling, and invariants;
  - status for `vmpGhostViewers`, `vmpFarSync`, and `vmpTicketLevels` (including % skipped tickets);
  - untrusted foreign mixin warnings and skipped shortcut notices;
  - `debugReport` status, last-minute phase timings, and Fabric API listeners running under the global lock.
- **`/threads tracker check`** — runs tracker invariant verification immediately and returns the summary.
- **`/threads tracker dump <label>`** — dumps `seenBy` visibility pairs to `config/rozb_threads/tracker-dump-<label>.txt` (label: `[a-zA-Z0-9_-]{1,32}`). Works even when stage 1 is off.

---

## 4. JVM Launch Flags (`-Drozb.threads.*`)

Pass before `-jar`, e.g. `java -Drozb.threads.verboseLogs=true -jar server.jar`. All 29 flags are defined in `ThreadsProps.java`.

### 4.1. General (4)

| Flag | Format | Default | Purpose |
|---|---|---|---|
| `-Drozb.threads.verboseLogs` | `boolean` | `false` | Emit detailed startup and periodic summary logs at `INFO` instead of `DEBUG` (overrides `verboseLogs` in config) |
| `-Drozb.threads.area.serial` | `boolean` | `false` | Force area phases to run one area at a time on a worker thread (`SERIAL_WORKER`), without the parallel pool (debug) |
| `-Drozb.threads.axiomVerify` | `boolean` | `false` | Testing: cross-check every cached Axiom permission response against a real check |
| `-Drozb.threads.debug.areaPool` | `int` `1..64` | unset | Testing: force area pool thread count, overriding config and CPU count |

### 4.2. Area Phase (12)

| Flag | Format | Default | Purpose |
|---|---|---|---|
| `-Drozb.threads.area.timeoutMs` | `long` | `20000` | Area phase barrier timeout, ms |
| `-Drozb.threads.area.mainReasons` | `boolean` | `true` | Timing and breakdown of main-thread entity reasons (disable with `=false`) |
| `-Drozb.threads.area.globalMobCap` | `boolean` | `false` | Enable vanilla world-wide mob cap on top of config |
| `-Drozb.threads.area.fastLayouts` | `boolean` | `false` | Force `fastLayouts` on top of config (already `true` by default) |
| `-Drozb.threads.area.layoutCheck` | `boolean` | `false` | Testing: verify reused chunk layouts against a full rebuild every tick |
| `-Drozb.threads.area.spawnCapSkip` | `boolean` | `false` | Force `spawnCapSkip` on top of config (already `true` by default) |
| `-Drozb.threads.area.spawnSkipCheck` | `boolean` | `false` | Testing: self-check skipped spawn categories |
| `-Drozb.threads.area.areaOrderByTime` | `boolean` | `false` | Force `areaOrderByTime` on top of config |
| `-Drozb.threads.area.speedCheck` | — | deprecated | `@Deprecated` since `0.1.22`: separate second speed pass removed; no effect |
| `-Drozb.threads.area.invariants.poiEvery` | `int` `>= 1` | `20` | POI invariant check interval in ticks (`violationMode: "strict"` only) |
| `-Drozb.threads.parallelMobCount` | `boolean` | `true` | Parallel mob counting inside `createState` (`MobCountPass`; disable with `=false`) |
| `-Drozb.threads.checkMobCount` | `boolean` | `false` | Testing: cross-check per-area mob counts with a second traversal on every recompute |

### 4.3. Tracker Phase (9)

| Flag | Format | Default | Purpose |
|---|---|---|---|
| `-Drozb.threads.tracker.timeoutMs` | `long` | `5000` | Tracker phase barrier timeout, ms |
| `-Drozb.threads.tracker.minPairs` | `int` | `2000` | Player × tracker pair threshold for entering parallel mode |
| `-Drozb.threads.tracker.strictVmpVersion` | `boolean` | `false` | Require an exact match with the verified VMP version instead of signature-based acceptance |
| `-Drozb.threads.tracker.spinMicros` | `long` `0..2000` | `0` | Busy-wait spin time for tracker pool workers between steps, µs |
| `-Drozb.threads.tracker.poolSendDirect` | `boolean` | `false` | Debug flag for direct sending on the tracker pool |
| `-Drozb.threads.tracker.step0From` | `int` `>= 0` | `2048` | Tracker count threshold for parallelizing step 0 and alternate `TrackerDispatchGate` entry |
| `-Drozb.threads.tracker.softCheckPeriod` | `int` `>= 1` | `1200` | Tracker invariant check period in `soft` mode, ticks |
| `-Drozb.threads.tracker.poolTick` | `boolean` | `false` | Force pooled tracker ticking on top of `trackerPool` |
| `-Drozb.threads.tracker.poolStep0` | `boolean` | `false` | Force pooled step 0 on top of `trackerPool` |

### 4.4. Test Harness / Fault Injection (4 — do not use in production!)

| Flag | Format | Default | Purpose |
|---|---|---|---|
| `-Drozb.threads.debug.invariantFault` | `long` | `0` | Negative control: on check #N, artificially removes an entity from the tick list to verify invariant failure detection |
| `-Drozb.threads.debug.trackerFail` | `s1@N` \| `s2@N` \| `s3@N` \| `m@N` | unset | Throws a single synthetic exception in a worker (`s1`/`s2`/`s3`) or main (`m`) thread starting at tracker phase `N` |
| `-Drozb.threads.debug.trackerHang` | `s1@N:ms` \| `s2@N:ms` \| `s3@N:ms` | unset | Stalls a tracker worker once for `ms` milliseconds starting at phase `N` |
| `-Drozb.threads.debug.shake` | `int` `1..100000` | unset | Schedule jitter: with `1/4` probability parks up to the given µs at lock and task boundaries in both phases |
