# Changelog

## 0.1.2 — 2026-12-06

- **JFR-driven hot-path optimizations (100% vanilla behavior preserved):**
  - **Per-phase worker caches for `ServerLevel.canSpawnEntitiesInChunk` and `ServerLevel.getWorldBorder()`:** avoids
    repeatedly probing the 100k-entry `chunkVisibility` map and `SavedDataStorage` on every spawn attempt and collision
    check within a phase (invalidated on safepoints and phase end).
  - **Phase-scoped 64×64 `AreaChunkMemo` with `ABSENT` caching:** expands the per-worker chunk cache from 32×32 to
    64×64, caches missing chunks for `load = false` lookups, preserves entries across areas within a phase (checking
    the 3×3 lock before cache lookup), and clears references when workers park at phase end.
  - **Lock-free primitive `ConcurrentLong2ObjectMap`:** replaced the `ConcurrentHashMap<Long, V>` wrapper with a
    zero-boxing open-chaining primitive `long` hash table (`VarHandle` acquire/release reads, copy-on-resize).
  - **Per-thread 2048-slot chunk cache in `MobCountPass`:** cuts repeated `getFullChunk` holder lookups across scattered
    entities in parallel mob counting.
  - **Division-free `AreaGrid.owns`:** replaces two `Math.floorDiv` calls per chunk access with range checks.
  - **Measured A/B impact (90 real network bots, 16 GiB heap, 8 threads):** tick P50 41.15 → 39.55 ms (−3.9%), avg
    43.51 → 42.59 ms (−2.1%), P95 55.5 → 53.0 ms (−4.5%), `ChunkPos` allocations −58% (−4.3 GB / 90 s), `Long`
    boxing −88% (−2.1 GB / 90 s), G1 reclaimed garbage −23.7 GB (−7.3%), 0 lock violations.
- **Codebase cleanup & refactoring (−4.7k LoC, jar 746 KiB → 593 KiB):**
  - Removed legacy `dryrun/` profiler, stage 2.1 `AreaProbe`, `ExperimentNoGlobalMobCapMixin`, and unused experimental
    `trackerMode: "full"` (legacy configs with `"dryRun"` or `"trackerMode": "full"` remain backwards-compatible).
  - Centralized early mixin config loading into `EarlyConfig` and JVM system properties into `ThreadsProps`.
  - Split `TrackerPhase` (1,749 → 1,232 LoC) by extracting `TrackerStaging` and `VmpBridge`.
  - Added explicit `SERVER_STOPPED` cleanup (`AreaEntities`, `AreaChunks`, `AreaSpawn`, `AreaGate`) so buffers and
    caches are released cleanly on shutdown.
- **Area scheduler (`AreaPhase`) micro-optimization:** replaced boxed `ArrayList<Long>` pending/running queues with
  primitive arrays (`long[]` + `boolean[]` with head cursor), merged finish+pick under a single monitor acquisition, and
  skipped redundant `notifyAll()` wake-ups of the main thread during busy phases.

<details>
<summary>По-русски</summary>

- **Оптимизации горячих путей по JFR-профилю (100% ванильные правила сохранены):**
  - **Кэши `ServerLevel.canSpawnEntitiesInChunk` и `ServerLevel.getWorldBorder()` на время фазы:** убирают повторные обращения к карте видимости чанков и `SavedDataStorage` на каждой попытке спавна и проверке коллизий внутри фазы (сбрасываются на точках безопасности и в конце фазы).
  - **Кэш чанков `AreaChunkMemo` 64×64 на всю фазу с кэшированием `ABSENT`:** расширен с 32×32 до 64×64, запоминает отсутствующие чанки при `load = false`, сохраняется между областями внутри одной фазы (проверка замка 3×3 идёт до обращения к кэшу) и очищается, когда потоки засыпают в конце фазы.
  - **Примитивная lock-free `ConcurrentLong2ObjectMap`:** обёртка над `ConcurrentHashMap<Long, V>` заменена на хэш-таблицу цепочек по `long` без боксинга (`VarHandle` acquire/release на чтение, copy-on-resize).
  - **Кэш чанков на 2048 слотов на поток в `MobCountPass`:** сокращает повторные обращения к `getFullChunk` при параллельном подсчёте мобов.
  - **`AreaGrid.owns` без деления:** два `Math.floorDiv` на каждый запрос чанка заменены проверками диапазона.
  - **Парный A/B-замер (90 сетевых ботов, куча 16 ГБ, 8 потоков):** тик P50 `41,15 → 39,55 мс` (−3,9%), avg `43,51 → 42,59 мс` (−2,1%), P95 `55,5 → 53,0 мс` (−4,5%), аллокации `ChunkPos` −58% (−4,3 ГБ / 90 с), боксинг `Long` −88% (−2,1 ГБ / 90 с), собранный мусор G1 −23,7 ГБ (−7,3%), 0 нарушений замка.
- **Чистка кода и рефакторинг (−4,7 тыс. строк, jar 746 → 593 КБ):**
  - Удалены устаревший профилировщик `dryrun/`, проба `AreaProbe`, `ExperimentNoGlobalMobCapMixin` и неиспользуемый режим `trackerMode: "full"` (старые конфиги остаются обратно совместимыми).
  - Раннее чтение конфига вынесено в `EarlyConfig`, системные свойства JVM — в `ThreadsProps`.
  - `TrackerPhase` разбит (1 749 → 1 232 строки) с выделением `TrackerStaging` и `VmpBridge`.
  - Добавлена явная очистка буферов и кэшей при остановке сервера (`SERVER_STOPPED`).
- **Ускорение планировщика областей (`AreaPhase`):** очереди переведены с `ArrayList<Long>` на примитивные массивы (`long[]` + `boolean[]` с курсором), завершение и выдача следующей области объединены в один захват монитора, убраны лишние `notifyAll()` в середине фазы.

</details>

## 0.1.1 — 2026-12-06

### Configuration & Compatibility
- **Debug reporting is now opt-in (`debugReport.enabled: false` by default).** When enabled without an explicit
  `serverName`, the auto-generated `auto-xxxxxxxx` ID is stored in a separate `config/rozb_threads/.instance-id` file
  instead of rewriting `config.json`.
- **Optional vanilla global mob cap (`globalMobCap`, default `false`).** When enabled, enforces the vanilla world-wide
  mob cap (`maxPerChunk * spawnableChunks / 289`) on top of per-area and per-player caps.
- **VMP compatibility check by bytecode signatures.** Stage 1 no longer refuses to start solely because the VMP version
  string differs from the tested build; if all required VMP classes, methods and mixins match, the tracker stage enables
  with a warning (`-Drozb.threads.tracker.strictVmpVersion=true` restores strict string matching).
- **Autosave durability note.** `autosave._note` in generated `config.json` and the startup log explicitly note that
  spreading autosave over `spreadSeconds` widens the window of potential block loss on an unclean crash.

### Performance & Memory
- **Reduced per-tick allocations and GC pressure.** Pooled area entity buckets, CSR flat arrays for `AreaLayout` instead
  of hundreds of temporary lists, array-indexed chunk phase buffers, and reusable `SendBuffer` slots in the tracker.
- **Cached entity movement/flying speed (`AreaSpeedCache`).** Caches the max speed per `AttributeMap` without forcing
  `AttributeInstance` allocations on every mob twice per tick; invalidated on attribute changes.
- **Faster tracker staging pass.** Pre-extracted flat player arrays, early distance culling before `seenBy` lookups, and
  pool execution for unchanged staging trackers with exact VMP send order preserved.
- **Faster spawn skip pass.** Reusable per-worker scratch buffers and a flat player/mob-count snapshot once per chunk
  phase.
- **Measured A/B impact (8 threads, real network bots):**
  - 16 GiB heap, 90 bots: tracker −10% (`seq` −26%, `staging` −35%), P95 −2.7 ms, P99 −7.3 ms, entity rollbacks −4.3×.
  - 10 GiB heap, 85 bots: P50 −2.0 ms, P95 −5.6 ms, P99 −42.7 ms (−28%), Full GC count 13 → 7 (−46%), total GC pause
    time 40.5 s → 26.2 s (−35%), live heap −203 MiB.

## 0.1.0 — first public release

Minecraft 26.3 and 26.2 (separate jars built from the same source via `mc.gradle`), Fabric Loader 0.19.3+, Fabric API
0.154.2+, Java 25+. Server-side only.

- **Stage 0 — cheap caches.** The natural spawn state is computed every 2 ticks instead of every tick; Axiom
  permission checks are cached for 1 second (only when Axiom is installed).
- **Stage 1 — parallel entity tracker.** The "who sees whom" pass of VMP's tracker runs on a thread pool; packets are
  still sent from the main thread in the original order (`compute` mode). Requires VMP `0.2.0+beta.7.238+26.3` (26.3)
  or `0.2.0+beta.7.236+26.2` (26.2).
- **Stage 2 — areas.** The world is split into areas of 8×8 chunks; mobs, items, vehicles, TNT, natural spawning and
  random ticks of different areas run at the same time, each area thread holding a 3×3 lock of areas. Anything that
  reaches further (long teleports, large explosions, far points of interest, advancements, statistics) is deferred to
  the main thread at the barrier. Players, projectiles and non-vanilla entities stay on the main thread.
- **Spread autosave.** Changed chunks are written evenly over 30 seconds instead of in one tick.
- **VMP fixes.** `fixes.vmpGhostViewers` (on): a player who left the world is removed from all trackers.
  `fixes.vmpFarSync` (off, experimental): position resync for entities outside the simulation distance.
- **Compatibility.** Thread-safety guards for Lithium, C2ME, Alternate Current, lazy-ai, Ledger and Carpet counters;
  Fabric API event handlers of unknown mods run under one shared lock. Async, Fabrolia, Moonrise and
  fabric-per-player-spawns are detected and the conflicting parts are not enabled.
- **Status, safety and verification.** `/threads` shows what is enabled, phase timings and violation counters. A failed
  phase is finished by the main thread and the stage is switched off until restart. Every part has its own switch in
  `config/rozb_threads/config.json`. `MixinTargetsTest` verifies every mixin target against the Minecraft and VMP
  bytecode on both 26.3 and 26.2.
- **Statistics-only mode (`statsOnly`).** Measures baseline tick timings and entity/player counts without applying any
  mod mixins or changing gameplay.
- **Debug reporting (`debugReport`, on by default, opt-out via `"debugReport": {"enabled": false}`).** Periodic
  anonymised batches of tick timings and failures to a configurable HTTPS endpoint using an auto-generated
  `auto-xxxxxxxx` server name; MOTD, hostnames, player names, UUIDs, IPs and file paths in JVM flags (`<path>`) are
  not sent.
