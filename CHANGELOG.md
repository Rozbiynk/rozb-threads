# Changelog

## 1.1.5 — 2027-01-02

### Summary (for server admins)
- Reduced `debugReport` telemetry volume for entity profiles: reports now send `count: 1` per summary instead of raw entity-tick totals and follow the configured `periodSeconds` interval (at least 60 s), merging accelerated tick windows cleanly. `/threads` still updates every 1200 server ticks.

### Кратко (для админов)
- Снижен объём отладочных отчётов `debugReport` для профиля сущностей: вместо суммы сущность-тиков отправляется `count: 1`, а сводки уходят не чаще `periodSeconds` (минимум 60 с), объединяя ускоренные окна тиков. `/threads` по-прежнему обновляется каждые 1200 тиков сервера.

<details>
<summary>Technical details / Технические подробности</summary>

- **Entity profile telemetry throttling and count fix (`AreaEntityProfile`, `AreaEntities`, `DebugReporter`):**
  - Changed `DebugReporter.entityProfile(String)` to emit `count = 1` instead of raw entity-tick totals (averages and counts remain in the message text).
  - Added `AreaEntityProfile.mergeFrom` and `AreaEntityProfile.DebugAccumulator` to merge 1200-tick windows (including `/tick sprint`) and emit `entityProfile` summaries only once per `max(60_000, periodMillis)` wall-clock interval, resetting `windowStartMs` on clock rollback.
  - Exposed `DebugReporter.periodMillis()` and `DebugReporter.clockMillis()` and cleared `DEBUG_PROFILE` in `AreaEntities.reset()`.
  - Kept `/threads` (`AreaGate.entityProfileLine`) and `ThreadsLog.detail` updates at the existing 1200-server-tick cadence.
  - Added unit tests in `AreaEntityProfileTest` and updated `DebugReportTest`.

#### По-русски

- **Троттлинг и `count: 1` для телеметрии профиля сущностей (`AreaEntityProfile`, `AreaEntities`, `DebugReporter`):**
  - `DebugReporter.entityProfile(String)` теперь отправляет `count = 1` вместо суммы сущность-тиков (средние значения и количество остаются в тексте сообщения).
  - Добавлены `AreaEntityProfile.mergeFrom` и `AreaEntityProfile.DebugAccumulator`: окна по 1200 тиков (включая `/tick sprint`) объединяются и отправляются не чаще `max(60_000, periodMillis)` мс реального времени; при откате часов `windowStartMs` сбрасывается.
  - Добавлены `DebugReporter.periodMillis()` и `DebugReporter.clockMillis()`, в `AreaEntities.reset()` добавлен сброс `DEBUG_PROFILE`.
  - Обновление `/threads` (`AreaGate.entityProfileLine`) и `ThreadsLog.detail` сохранено раз в 1200 тиков сервера.
  - Добавлены юнит-тесты в `AreaEntityProfileTest` и обновлён `DebugReportTest`.

</details>

## 1.1.4 — 2027-01-01

### Summary (for server admins)
- `/threads` and `debugReport` now show which entity types (`villager`, `item`, `zombie`, etc.) use the most tick time — both in parallel areas and on the main thread, with negligible overhead (sampled 1 in 16 ticks).

### Кратко (для админов)
- В `/threads` и `debugReport` появилась разбивка времени тика по типам сущностей (жители, предметы, мобы и т.д.) в областях и на главном потоке — сразу видно, что именно грузит сервер, почти без нагрузки (замер 1 тик из 16).

<details>
<summary>Technical details / Технические подробности</summary>

- **Per-entity-type profiling for parallel areas and main thread (`AreaEntityProfile`, `AreaPhase`, `AreaEntities`, `MainReasons`, `AreaGate`, `ThreadsReport`, `DebugReporter`):**
  - Added lock-free, allocation-free per-worker `WorkerAcc` primitive arrays indexed by entity type registry ID, sampled on 1 of every 16 server ticks (`SAMPLE_STRIDE = 16`) during parallel area execution and drained on the main thread outside the phase via `AreaPhase.drainEntityProfile`.
  - Added `MainReasons.mergeFrom` and server-tick-normalized aggregation over `PROFILE_PERIOD_TICKS = 1200` server ticks covering all `MainReasons.Kind` categories (not only fallback kinds).
  - Exposed the area entity-type breakdown line in `/threads` (`AreaGate.entityProfileLine`) with an early warm preview before the first full 1200-tick window.
  - Emitted compact `entityProfile` events in `debugReport` for both `areas` and `main` (bounded cleanly to `DebugText.MAX_MSG` without mid-entry truncation).
  - Added unit tests in `AreaEntityProfileTest` and `DebugReportTest`.

#### По-русски

- **Профиль по типам сущностей для областей и главного потока (`AreaEntityProfile`, `AreaPhase`, `AreaEntities`, `MainReasons`, `AreaGate`, `ThreadsReport`, `DebugReporter`):**
  - Добавлен поточный накопитель `WorkerAcc` на примитивных массивах по id типа сущности из реестра без замков и аллокаций; замер идёт 1 тик из 16 серверных (`SAMPLE_STRIDE = 16`) в фазе областей и сливается на главном потоке вне фазы через `AreaPhase.drainEntityProfile`.
  - Добавлен `MainReasons.mergeFrom` и сводка по серверным тикам (`PROFILE_PERIOD_TICKS = 1200`) по всем категориям `MainReasons.Kind`, а не только по отказам.
  - Строка разбивки по типам сущностей в областях выводится в `/threads` (`AreaGate.entityProfileLine`), с предварительным заполнением до конца первого полного окна.
  - В `debugReport` отправляются компактные события `entityProfile` для `areas` и `main` (с аккуратной обрезкой по границам записей до `DebugText.MAX_MSG`).
  - Добавлены юнит-тесты в `AreaEntityProfileTest` и `DebugReportTest`.

</details>

## 1.1.3 — 2027-01-01

### Summary (for server admins)
- Fixed rare lock warnings in logs caused by mobs/copper golems carrying lodestone compasses, goats preparing to ram near area borders, mob pathfinding, and entities falling off ladders.

### Кратко (для админов)
- Убраны редкие предупреждения замка областей в логах (от мобов и медных големов с магнетитовым компасом, коз у границ областей, поиска пути и падений с лестниц).

<details>
<summary>Technical details / Технические подробности</summary>

- **Off-lock read fixes observed in production telemetry (`AreaLodestoneCompassMixin`, `AreaPathNavigationMixin`, `AreaPrepareRamMixin`, `AreaFallLocationMixin`, `AreaNavigationGuard`):**
  - Deferred off-lock `LodestoneTracker` POI checks inside `CompassItem.inventoryTick` (e.g., mobs/copper golems carrying a lodestone compass bound to a distant area) to the main thread via `AreaBarrier.world`, re-validating entity removal, non-empty stack, and unchanged tracker component before calling `LodestoneTracker.tick`.
  - Guarded `PathNavigation.isStableDestination` against reading blocks outside the worker's 3×3 chunk lock (returning `false`).
  - Guarded `PrepareRamNearestTarget.isWalkableBlock` (e.g., goats preparing a ram near area borders) using a 1-block XZ margin inside the 3×3 lock so `WalkNodeEvaluator.getPathTypeStatic` does not inspect neighboring blocks outside the lock.
  - Guarded `FallLocation.getCurrentFallLocation` when `lastClimbablePos` lies outside the worker's 3×3 chunk lock (returning `FallLocation.OTHER_CLIMBABLE`).
  - Added `AreaNavigationGuard.canReadBlock` and `canReadBlockWithNeighbors` with unit tests covering positive, negative, and `size=4` boundaries.

#### По-русски

- **Исправления обращений вне замка 3×3 по данным телеметрии (`AreaLodestoneCompassMixin`, `AreaPathNavigationMixin`, `AreaPrepareRamMixin`, `AreaFallLocationMixin`, `AreaNavigationGuard`):**
  - Проверка привязки компаса магнетита в `CompassItem.inventoryTick` (например, медные големы или другие мобы с компасом, привязанным к далёкой области) при цели вне замка 3×3 переносится на главный поток через `AreaBarrier.world` с повторной проверкой, что сущность жива, стак не пуст и компонент трекера не изменился.
  - В `PathNavigation.isStableDestination` добавлена проверка границ замка 3×3 (вне замка возвращается `false`).
  - В `PrepareRamNearestTarget.isWalkableBlock` (например, козы при выборе позиции для тарана у границы области) добавлена проверка с запасом в 1 блок по XZ, чтобы `WalkNodeEvaluator.getPathTypeStatic` не читал соседние блоки за границей замка.
  - В `FallLocation.getCurrentFallLocation` добавлена проверка границ замка 3×3 для `lastClimbablePos` (вне замка возвращается `FallLocation.OTHER_CLIMBABLE`).
  - Добавлены хелперы `AreaNavigationGuard.canReadBlock` и `canReadBlockWithNeighbors` и юнит-тесты для положительных, отрицательных границ и `size=4`.

</details>

## 1.1.2 — 2027-01-01

### Summary (for server admins)
- Fixed InvRestore cache edge cases so saved player snapshots are not lost on interrupted shutdowns or skipped due to false "already saved" checks.

### Кратко (для админов)
- Исправлены редкие ошибки кэша InvRestore: снимки инвентаря больше не теряются при прерванной остановке сервера и не пропускаются из-за ложного признака «уже сохранено».

<details>
<summary>Technical details / Технические подробности</summary>

- Fixed lost InvRestore writes when shutdown is interrupted. The server waits for accepted writes to finish and logs a warning every 30 seconds if storage stalls.
- Fixed three false clean saves in the InvRestore cache. It now checks the full sequence of snapshot IDs and tracks the current storage instance separately for each player UUID.
- Added regression tests for shutdown with an active write, a queued replacement and a second player, as well as all three cache cases. Verified the cache cases with InvRestore 0.2.2 on Fabric 26.3.

#### По-русски

- Исправлена потеря записей InvRestore при прерванной остановке сервера. Сервер ждёт завершения уже принятых записей и пишет предупреждение раз в 30 секунд, если хранилище зависло.
- Исправлены три ложных признака чистого сохранения в кэше InvRestore. Теперь проверяется полная последовательность идентификаторов снимков, а текущий экземпляр хранилища отслеживается отдельно для каждого UUID игрока.
- Добавлены регрессионные тесты для остановки с активной записью, заменой в очереди и вторым игроком, а также для всех трёх случаев кэша. Случаи кэша проверены с InvRestore 0.2.2 на Fabric 26.3.

</details>

## 1.1.1 — 2027-01-01

### Summary (for server admins)
- General stability and cleanup fixes across parallel world ticking, entity tracker, and InvRestore cache (fixes rare mob-cap and shutdown edge cases and frees resources cleanly on world unload).

### Кратко (для админов)
- Улучшена стабильность параллельного тика, трекера сущностей и кэша InvRestore: исправлены редкие граничные случаи при счёте мобов, остановке сервера и выгрузке миров.

<details>
<summary>Technical details / Технические подробности</summary>

- **InvRestore cache safety & lifecycle (`InvRestoreCache`, `InvRestoreServerMixin`):**
  - Fixed fallback and barrier edge cases, cleaned up temporary files on server shutdown, prevented per-player epoch/slot leaks, and wired shutdown cleanup via `InvRestoreServerMixin`.
- **Area parallel tick fixes (`AreaSpawn`, `AreaChunks`, `AreaPhase`, `AreaRuntime`, `AreaNavigationSet`):**
  - Fixed a mob cap refresh race in `AreaSpawn.begin` and ran small batches (`< 8`) serially in `AreaChunks`.
  - Wired world unload cleanup via `ServerLevelEvents.UNLOAD` -> `AreaRuntime.forgetLevel`, added missing mutator overrides in `AreaNavigationSet`, and tightened interrupt barrier tracking (`workersStopped`).
  - Migrated `AreaAlternateCurrentMixin` and `AreaNeighborUpdaterMixin` from `ThreadLocal` to per-worker fields on `AreaPhase.Worker`.
- **Tracker, diagnostics & config hardening (`TrackerPhase`, `TrackerRuntime`, `TrackerPool`, `GhostViewers`, `DebugReporter`, `ThreadsConfig`, `RozbThreads`):**
  - Added one-shot abandon cleanup and server/world unload cleanup, added quarantine checks in `GhostViewers`, and re-checked `cancel` after `beforeTask` in `TrackerPool`.
  - Consolidated stall-clock publication to a single `volatile long activeTickStart` in `DebugReporter`, added atomic-move fallback and temp-file cleanup in `ThreadsConfig`, and hardened `RozbThreads.refreshSafely`.
  - Documented `debugReport.spoolMaxMegabytes` and `debugReport.spoolMaxDays` as reserved keys.
- **Structural refactoring:**
  - Split the six largest classes (`InvRestoreCache`, `TrackerPhase`, `TrackerRuntime`, `AreaChunks`, `AreaPhase`, `AreaEntities`) into 14 focused collaborators while preserving existing facades and mixin/test contracts (keeping `AreaPhase` and `WorkerPhaseCache` pure Java), and deduplicated `SpreadSave` logging.
- **Verification:**
  - Clean build and unit test suites (`./gradlew clean build --stacktrace`) passed on both MC 26.3 and MC 26.2 (`517` tests each, 0 failures, 1 pre-existing skip without external deploy config dir; `35/35` in `ThreadsConfigTest` with deploy configs).
  - Live Fabric 26.3 52-mod stand runs passed: `slowTick` detection, byte-identical tracker dumps across `off` / `compute` / `compute-pool`, and strict parallel area tick + parallel mob count + TNT + `save-all flush` with 0 invariant violations.

#### По-русски

- **Надёжность и жизненный цикл кэша InvRestore (`InvRestoreCache`, `InvRestoreServerMixin`):**
  - Исправлены граничные случаи fallback и барьеров, добавлена очистка временных файлов при остановке сервера, устранены утечки эпох/слотов игроков, подключена очистка при остановке через `InvRestoreServerMixin`.
- **Исправления параллельного тика областей (`AreaSpawn`, `AreaChunks`, `AreaPhase`, `AreaRuntime`, `AreaNavigationSet`):**
  - Исправлена гонка обновления лимита мобов в `AreaSpawn.begin`, малые батчи (`< 8`) в `AreaChunks` переведены в последовательный проход.
  - Подключена очистка при выгрузке мира через `ServerLevelEvents.UNLOAD` -> `AreaRuntime.forgetLevel`, добавлены недостающие переопределения мутаторов в `AreaNavigationSet`, усилен учёт барьера при прерывании (`workersStopped`).
  - `AreaAlternateCurrentMixin` и `AreaNeighborUpdaterMixin` перенесены с `ThreadLocal` на поля `AreaPhase.Worker`.
- **Укрепление трекера, диагностики и конфига (`TrackerPhase`, `TrackerRuntime`, `TrackerPool`, `GhostViewers`, `DebugReporter`, `ThreadsConfig`, `RozbThreads`):**
  - Добавлены однократная очистка при abandon и очистка при остановке сервера/выгрузке мира, проверка карантина в `GhostViewers` и повторная проверка `cancel` после `beforeTask` в `TrackerPool`.
  - Публикация часов зависания в `DebugReporter` сведена к одному `volatile long activeTickStart`, в `ThreadsConfig` добавлены запасной путь атомарной записи и очистка временных файлов, укреплён `RozbThreads.refreshSafely`.
  - Ключи `debugReport.spoolMaxMegabytes` и `debugReport.spoolMaxDays` помечены в документации как зарезервированные.
- **Структурный рефакторинг:**
  - Шесть крупнейших классов (`InvRestoreCache`, `TrackerPhase`, `TrackerRuntime`, `AreaChunks`, `AreaPhase`, `AreaEntities`) разделены на 14 сфокусированных классов-помощников с сохранением существующих фасадов и контрактов миксинов/тестов (`AreaPhase` и `WorkerPhaseCache` остались на чистой Java), устранено дублирование логирования в `SpreadSave`.
- **Проверка:**
  - Чистая сборка и юнит-тесты (`./gradlew clean build --stacktrace`) пройдены на MC 26.3 и MC 26.2 (по `517` тестов, 0 падений, 1 существующий пропуск без внешнего каталога конфигов деплоя; с ним `ThreadsConfigTest` — `35/35`).
  - Живые прогоны на стенде Fabric 26.3 (52 мода) пройдены: детектор `slowTick`, побайтно одинаковые дампы трекера в `off` / `compute` / `compute-pool` и строгий прогон параллельного тика областей + параллельного счёта мобов + TNT + `save-all flush` с 0 нарушений инвариантов.

</details>

## 1.1.0 — 2026-12-31

### Summary (for server admins)
- No more log spam: startup is now a single summary line, periodic reports moved to debug (restore with `"verboseLogs": true`), and false warnings for optional mods (VMP, Axiom) are gone.
- TNT chains and bedrock breakers now match vanilla tick order automatically, while distant TNT areas still run in parallel; Carpet counters/loggers switch cleanly to vanilla order.
- Added automatic VMP + C2ME optimization skipping unchanged ticket updates, plus safety checks against conflicting third-party mixins.

### Кратко (для админов)
- В логах больше нет спама: при старте выводится одна краткая строка, минутные отчёты перенесены в `DEBUG` (можно вернуть через `"verboseLogs": true`), убраны ложные предупреждения об отсутствующих необязательных модах (VMP, Axiom).
- Цепочки TNT и бедрок-брейкеры работают в ванильном порядке без потери параллельности в далёких зонах; при включённых счётчиках и логгерах Carpet мод автоматически переходит в ванильный порядок.
- Добавлено ускорение связки VMP + C2ME (пропуск лишних обновлений тикетов) и автоматическая защита от конфликтующих сторонних миксинов.

<details>
<summary>Technical details / Технические подробности</summary>

- **Vanilla TNT tick ordering (`AreaTntOrder`) & `MAIN_FIFO` for Carpet counters/loggers (`AreaSerial`):**
  - Added whole-area transitive promotion in XZ when `PrimedTnt` is present — covering trajectories, blast radius, `pushedOut` margin, passengers (routing TNT-carrying vehicles to the main thread), and incoming neighbors across a 2-ring scan — so TNT interactions match vanilla order while distant TNT areas continue ticking in parallel.
  - Added `deferFrom` tail deferral for TNT-bearing buckets when an entity is pushed out of its area mid-tick, avoiding explosion-order inversions.
  - Added explicit `AreaSerial.Mode` (`PARALLEL`, `SERIAL_WORKER`, `MAIN_FIFO`): active Carpet / Carpet TIS Addition counters and loggers now run entities through vanilla main-thread FIFO iteration (`MAIN_FIFO`) instead of `byArea -> main`, taking precedence over `-Drozb.threads.area.serial=true`.
- **Quiet console logs by default (`ThreadsLog`, `verboseLogs`):**
  - Collapsed startup logging to a single concise `INFO` summary line (`rozb-threads <version> загружен, конфиг ...; области ...; трекер ...; автосохранение ...; подробности: /threads`) and moved per-subsystem startup lines, periodic 1200-tick phase/cache reports, verification notices, and autosave finish messages to `DEBUG`.
  - Added `"verboseLogs": false` in `config.json` and `-Drozb.threads.verboseLogs=true` to restore detailed `INFO` output; live `/threads` summaries and `debugReport` data collection remain unchanged.
  - Removed spurious `WARN` messages for default-enabled `areaChunkCache`, absent optional VMP (`vmpGhostViewers`, `vmpFarSync`), and Sponge Mixin probes for optional `AxiomServer` / `NearbyEntityTracking` (gated via `isModLoaded` in `ThreadsMixinPlugin` and `TrackerGate`); capped repeated `refreshSafely()` warnings at 3.
- **VMP + C2ME ticket-level skip (`fixes.vmpTicketLevels`) & foreign mixin observer (`ForeignMixinObserver`, `ForeignMixinGuards`):**
  - Rewrites C2ME's `fakeLevel()` stub in `DistanceManager.tickTickets` to read C2ME's managed ticket level (`TheChunkSystem.vanillaIf$getManagedLevel(pos)`), skipping unchanged updates before `vanillaIf$setLevel` (with a post-`MixinSquared` fallback pass).
  - Observes bytecode of critical classes (`NaturalSpawner`, `ServerChunkCache`, `Level`, `Brain`, `DistanceManager`, `NearbyEntityTracking`), skips optional shortcut mixins overwritten by foreign `@Overwrite`s, and disables `AreaBrainMixin` / `AreaLevelChunkMixin` fast paths when untrusted foreign mixins touch them (reported in logs and `/threads`).
- **Documentation:**
  - Added complete bilingual reference manuals (`docs/REFERENCE.md`, `docs/REFERENCE.ru.md`) covering every subsystem, `/threads` command, `config.json` key, and all 29 `-Drozb.threads.*` JVM flags.
  - Synced `README.md` and `README.ru.md` with `fixes.vmpTicketLevels`, `verboseLogs`, `debugReport` spool/slow-tick options, and TNT/Carpet ordering notes.
- **Verification:**
  - Clean build and unit test suites (`./gradlew clean build --stacktrace`) passed on both MC 26.3 and MC 26.2 (`504` tests each, 0 failures, 1 pre-existing skip: `ThreadsConfigTest.deployConfigsParseWithoutWarnings`).
  - 100,000-case random differential oracle verified `AreaTntOrder` with 0 mismatches on both versions; live MC 26.3 tests verified the 1-overhead bedrock-breaker contraption (48/48 bedrock intact in parallel and `/log explosions`), concurrent execution of distant TNT areas, dynamic `pushedOut` and incoming-mob cases, and quiet/verbose startup logs with 0 `rozb-threads` warnings.

#### По-русски

- **Ванильный порядок тиков динамита (`AreaTntOrder`) и `MAIN_FIFO` для счётчиков/логгеров Carpet (`AreaSerial`):**
  - Добавлен транзитивный перенос целых областей в XZ при наличии `PrimedTnt` — с учётом траектории, радиуса взрыва, запаса на `pushedOut`, пассажиров (транспорт с TNT идёт на главный поток) и входящих соседей из 2 колец: порядок взрывов совпадает с ванилью, а далёкие независимые области с TNT продолжают тикать параллельно.
  - Добавлено откладывание всего хвоста бакета с TNT (`deferFrom`) при динамическом вылете сущности за пределы области посреди тика, чтобы исключить инверсию порядка взрывов.
  - Введён явный `AreaSerial.Mode` (`PARALLEL`, `SERIAL_WORKER`, `MAIN_FIFO`): при активных счётчиках и логгерах Carpet / Carpet TIS Addition сущности идут исходным последовательным обходом на главном потоке (`MAIN_FIFO`) вместо `byArea -> main` (приоритет над `-Drozb.threads.area.serial=true`).
- **Тихий вывод в консоль по умолчанию (`ThreadsLog`, `verboseLogs`):**
  - Старт сжат до одной краткой строки `INFO` (`rozb-threads <версия> загружен, конфиг ...; области ...; трекер ...; автосохранение ...; подробности: /threads`); подробные сообщения запуска, периодические отчёты каждые 1200 тиков миров, сверки и завершение проходов автосохранения переведены в `DEBUG`.
  - Добавлены ключ `"verboseLogs": false` в `config.json` и свойство `-Drozb.threads.verboseLogs=true` для возврата подробного вывода на `INFO`; живые сводки в `/threads` и сбор `debugReport` не изменились.
  - Убраны ложные `WARN` при штатно включённом `areaChunkCache`, отсутствии необязательного VMP (`vmpGhostViewers`, `vmpFarSync`) и проверках Mixin для опциональных `AxiomServer` / `NearbyEntityTracking` (закрыто через `isModLoaded` в `ThreadsMixinPlugin` и `TrackerGate`); повтор ошибок в `refreshSafely()` ограничен 3 сообщениями.
- **Пропуск неизменённых тикетов VMP + C2ME (`fixes.vmpTicketLevels`) и наблюдатель чужих миксинов (`ForeignMixinObserver`, `ForeignMixinGuards`):**
  - Переписывает заглушку C2ME `fakeLevel()` в `DistanceManager.tickTickets` на чтение реального управляемого уровня C2ME (`TheChunkSystem.vanillaIf$getManagedLevel(pos)`), пропуская неизменённые обновления до `vanillaIf$setLevel` (с запасным проходом после `MixinSquared`).
  - Отслеживает байткод критических классов (`NaturalSpawner`, `ServerChunkCache`, `Level`, `Brain`, `DistanceManager`, `NearbyEntityTracking`), пропускает опциональные миксины-ускорения при чужом `@Overwrite` и отключает быстрые пути `AreaBrainMixin` / `AreaLevelChunkMixin` при вмешательстве недоверенных чужих миксинов (с выводом в лог и `/threads`).
- **Документация:**
  - Добавлены полные справочники на русском и английском (`docs/REFERENCE.ru.md`, `docs/REFERENCE.md`) со всеми подсистемами, командами `/threads`, ключами `config.json` и всеми 29 флагами JVM `-Drozb.threads.*`.
  - В `README.ru.md` и `README.md` добавлены `fixes.vmpTicketLevels`, `verboseLogs`, параметры спула и медленных тиков `debugReport`, а также пояснения про порядок TNT и Carpet.
- **Проверка:**
  - Чистая сборка и юнит-тесты (`./gradlew clean build --stacktrace`) пройдены на MC 26.3 и MC 26.2 (по `504` теста, 0 падений, 1 существующий пропуск: `ThreadsConfigTest.deployConfigsParseWithoutWarnings`).
  - Дифференциальный оракул (100 000 случайных раскладок на версию) подтвердил `AreaTntOrder` с 0 расхождений; живые прогоны на MC 26.3 подтвердили работу бедрок-брейкера (48/48 бедрока в параллельном режиме и с `/log explosions`), параллельный тик двух далёких зон с TNT, динамический `pushedOut` / входящего моба и тихий/подробный вывод старта с 0 предупреждений `rozb-threads`.

</details>

## 1.0.0 — 2026-12-28

### Summary (for server admins)
- First stable release for Minecraft 26.3 and 26.2 (Fabric, Java 25+): parallel entity and chunk ticking, parallel entity tracker over VMP, smooth spread autosaves, and built-in caches for Lithium, VMP, Ledger, InvRestore, and Axiom.

### Кратко (для админов)
- Первый стабильный релиз для Minecraft 26.3 и 26.2 (Fabric, Java 25+): параллельный тик сущностей и чанков, параллельный трекер поверх VMP, плавное автосохранение без фризов и встроенные кэши для Lithium, VMP, Ledger, InvRestore и Axiom.

<details>
<summary>Technical details / Технические подробности</summary>

- **First stable release (`1.0.0`)** for Minecraft **26.3** and **26.2** (server-side Fabric, Java 25+), promoted from `0.1.24` after over 1,000 combined server-hours across three production Fabric 26.3 survival servers with different modpacks (over 700 hours with online players, up to 28 concurrent players) and zero parallel-phase crashes, timeouts, or stage fallbacks since `0.1.20`.
- **Codebase parity with `0.1.24`** — full release feature set:
  - Parallel world ticking by 8×8-chunk areas with 3×3 locks (`stages.entities`), parallel mob counting alongside Lithium (`MobCountPass`, zero-allocation section iterator, `ChunkLookupCache`), flat `Brain` snapshots & sensor sorting, 3×3 `PathNavigation` guards, and off-thread `ChunkMap` tracking protection.
  - Parallel entity tracker phase over VMP (`stages.tracker`, `trackerPool`, per-world `TrackerDispatchGate` hysteresis, and `poolTickStep` threshold), sending packets from the main thread in original order.
  - Spread scheduled autosaves (`autosave.spread`, 30 s) and bounded background file writes (`autosave.asyncFiles` with safety barriers for `<uuid>.dat` and `level.dat`).
  - Default Stage 0 caches & fixes: `createStateCache`, `axiomPermCache`, `invRestoreCache` (background streaming, zero join warm-up), `ledgerFastLog`, and `vmpGhostViewers`.
  - Compatibility: `fabric-per-player-spawns`, Lithium, C2ME, VMP, ServerCore, ScalableLux, Alternate Current, lazy-ai, Ledger, InvRestore, Collective, Axiom, Carpet (serial fallback during profiling/counters), and D2Save (auto-disables `autosave.asyncFiles`).
  - Opt-in anonymous diagnostics (`debugReport.enabled: false` by default) and `statsOnly` measurement mode.
- **Verification:**
  - Clean build and unit test suites (`./gradlew clean`, `./gradlew build --stacktrace`) re-verified on both MC 26.3 and MC 26.2 (460 tests each, 0 failures, 1 pre-existing skip: `ThreadsConfigTest.deployConfigsParseWithoutWarnings`).

#### По-русски

- **Первый стабильный релиз (`1.0.0`)** для Minecraft **26.3** и **26.2** (серверный Fabric, Java 25+), повышенный с `0.1.24` после более чем 1 000 суммарных серверо-часов на трёх живых серверах выживания Fabric 26.3 с разными сборками модов (более 700 часов с игроками онлайн, до 28 игроков одновременно) при нуле падений параллельных фаз, таймаутов и отключений этапов начиная с `0.1.20`.
- **Код совпадает с `0.1.24`** — полный состав возможностей релиза:
  - Параллельный тик мира по областям 8×8 чанков с замками 3×3 (`stages.entities`), параллельный счёт мобов вместе с Lithium (`MobCountPass`, обход секций без лишних аллокаций, `ChunkLookupCache`), плоские снимки `Brain` и сортировка сенсоров, защита 3×3 в `PathNavigation` и перехват чужих внепотоковых обращений к `ChunkMap`.
  - Параллельная фаза трекера сущностей поверх VMP (`stages.tracker`, `trackerPool`, гистерезис `TrackerDispatchGate` на мир и порог `poolTickStep`), отправка пакетов с главного потока в исходном порядке.
  - Растянутое плановое автосохранение (`autosave.spread`, 30 с) и ограниченная фоновая запись файлов (`autosave.asyncFiles` с барьерами для `<uuid>.dat` и `level.dat`).
  - Кэши и исправления этапа 0 по умолчанию: `createStateCache`, `axiomPermCache`, `invRestoreCache` (потоковая фоновая запись без прогрева при входе), `ledgerFastLog` и `vmpGhostViewers`.
  - Совместимость: `fabric-per-player-spawns`, Lithium, C2ME, VMP, ServerCore, ScalableLux, Alternate Current, lazy-ai, Ledger, InvRestore, Collective, Axiom, Carpet (переход в один поток на время профилирования/счётчиков) и D2Save (автоматически отключает `autosave.asyncFiles`).
  - Opt-in анонимная отладочная отправка (`debugReport.enabled: false` по умолчанию) и режим замера `statsOnly`.
- **Проверка:**
  - Чистая сборка и юнит-тесты (`./gradlew clean`, `./gradlew build --stacktrace`) повторно пройдены на MC 26.3 и MC 26.2 (по 460 тестов, 0 падений, 1 существующий пропуск: `ThreadsConfigTest.deployConfigsParseWithoutWarnings`).

</details>

## 0.1.24 — 2026-12-28

- **Parallel mob counting with Lithium & zero-allocation section values (`MobCountPass`, `AreaChunks`, `ChunkLookupCache`, `ConcurrentLong2ObjectMap`):**
  - Added a one-time `MethodHandle` bridge to Lithium's `ChunkAwareEntityIterable#lithium$IterateEntitiesInTrackedSections()` with negative class caching (`SourceResolver`), so `MobCountPass` runs on the shared pool alongside Lithium instead of falling back to serial counting.
  - Overrode `ConcurrentLong2ObjectMap.values()` with a zero-allocation `ObjectIterator<V>` (avoiding per-section `BasicEntry` allocations during Lithium section iteration).
  - Extracted `ChunkLookupCache<V>` (2048-slot direct-mapped cache) and wired it into both `MobCountPass` and serial `AreaChunks.Counting` (cleared in `finally` and on reset, skipping cache writes when `getter.query` throws).
- **Tracker dispatch hysteresis gate & pool tick threshold (`TrackerDispatchGate`, `TrackerPhase`):**
  - Added per-world `TrackerDispatchGate` with 75%..100% hysteresis that enters parallel mode either by tracked pairs (`>= minPairs`) or by total tracked entities (`tracker2ChunkPos.size() + stagingTrackers.size() >= 2500` when `poolStep0` is enabled), preventing serial VMP fallback on worlds with many entities and few players.
  - Skipped waking the tracker pool in `poolTickStep` when total zone tick items are `< 256` (unless `minPairs <= 0` or tracker debug is active), keeping `replayPooled()` active so all trackers still tick on the main thread without `SendBuffer` overhead.
- **Worker stack classification & filtering (`WorkerStacks`, `DebugReporter`):**
  - Excluded `rozb-threads-status` from `slowTick` worker stack dumps.
  - Added thread-role labels (`area-*`, `tracker-*`, `*-io`, other `rozb-threads-*`) and prioritized compute workers ahead of background I/O threads (`maxIo = 1`).
- **Verification:**
  - Unit tests (`./gradlew build`, MC 26.3 and `:mc-26.2:test`): 460 tests on MC 26.3 and 460 tests on MC 26.2, 0 failures, 1 pre-existing skip (`ThreadsConfigTest.deployConfigsParseWithoutWarnings`).
  - Live MC 26.3 Fabric stand (52 mods including Lithium 0.26.4, VMP, C2ME, Carpet, Ledger; `strict` mode): parallel mob count verified with Lithium (both without C2ME and with C2ME alongside live players), `tracker-same.py` byte-identical dumps across `off` / `compute` / `compute-pool` (20 bots, 60 steps, 0 discrepancies), low-pairs/high-entity gate activation (2688 entities, 1 bot, 0 discrepancies), and `slowtick-stand.sh` PASS with 0 `rozb-threads-status` entries. Note: the `poolTickStep < 256` early-exit path was covered by unit tests rather than triggered directly in the live stand run, and the stand-only `checkFast` recount check diverged from `createState` with C2ME after all players left (0 online).

<details>
<summary>По-русски</summary>

- **Параллельный счёт мобов с Lithium и обход значений секций без лишних аллокаций (`MobCountPass`, `AreaChunks`, `ChunkLookupCache`, `ConcurrentLong2ObjectMap`):**
  - Добавлен одноразовый мост `MethodHandle` к `ChunkAwareEntityIterable#lithium$IterateEntitiesInTrackedSections()` с негативным кэшированием неизвестного класса (`SourceResolver`), чтобы `MobCountPass` работал в общем пуле вместе с Lithium, а не уходил в последовательный обход.
  - Переопределён `ConcurrentLong2ObjectMap.values()` с `ObjectIterator<V>` без аллокации `BasicEntry` на каждую секцию при обходе Lithium.
  - Выделен `ChunkLookupCache<V>` (прямо-отображаемый кэш на 2048 слотов) и подключён в `MobCountPass` и в последовательный `AreaChunks.Counting` (очищается в `finally` и при сбросе, не пишет в кэш при исключении из `getter.query`).
- **Гистерезис входа в параллельный трекер и порог пула в `poolTickStep` (`TrackerDispatchGate`, `TrackerPhase`):**
  - Добавлен `TrackerDispatchGate` на мир с гистерезисом 75%..100%: вход в параллельный режим идёт либо по числу пар (`>= minPairs`), либо по общему числу трекеров (`tracker2ChunkPos.size() + stagingTrackers.size() >= 2500` при включённом `poolStep0`), чтобы трекер не сваливался в последовательный VMP при большом числе сущностей и малом числе игроков.
  - В `poolTickStep` пул не будится, если суммарно меньше 256 тикаемых трекеров (кроме `minPairs <= 0` и отладки трекера); `replayPooled()` остаётся активным и напрямую оттикивает их на главном потоке без `SendBuffer`.
- **Классификация и фильтрация стеков рабочих потоков (`WorkerStacks`, `DebugReporter`):**
  - Поток `rozb-threads-status` исключён из снимков `slowTick`.
  - Добавлены метки ролей потоков (`area-*`, `tracker-*`, `*-io`, прочие `rozb-threads-*`), вычислительные воркеры ставятся выше фоновых `*-io` потоков (`maxIo = 1`).
- **Проверка:**
  - Юнит-тесты (`./gradlew build`, MC 26.3 и `:mc-26.2:test`): по 460 тестов на MC 26.3 и MC 26.2, 0 падений, 1 существующий пропуск (`ThreadsConfigTest.deployConfigsParseWithoutWarnings`).
  - Живой стенд MC 26.3 Fabric (52 мода, включая Lithium 0.26.4, VMP, C2ME, Carpet, Ledger; режим `strict`): параллельный счёт мобов подтверждён с Lithium (без C2ME и с C2ME при живых ботах), `tracker-same.py` дал побайтно одинаковые дампы в `off` / `compute` / `compute-pool` (20 ботов, 60 шагов, 0 расхождений), вход `TrackerDispatchGate` по числу сущностей при 0 пар подтверждён (2688 сущностей, 1 бот, 0 расхождений), `slowtick-stand.sh` — PASS с 0 записей `rozb-threads-status`. Ветка раннего выхода `poolTickStep < 256` проверена юнит-тестами (на живом стенде не запускалась), а стендовый `checkFast` с C2ME при 0 игроков ожидаемо расходится с `createState` по сырому обходу `recount()`.

</details>

## 0.1.23 — 2026-12-24

- Fixed a five-second stall during mob counting on Minecraft 26.3. A biome lookup could request a chunk from the main thread while it was waiting for the worker. The main thread now reads spawn costs after collection. This can increase the time spent in createState.
- Isolate unfinished mob counts on timeout. Reuse area counts within each batch and avoid waking the pool for a single chunk of work.
- Skip a second pass over VMP trackers when all current entries have already been handled. Release obsolete tracker and player references when activity drops. Preserve visibility checks and replay order.
- Reduce allocation on successful pool steps, reuse area IDs, cache listener counters and skip unused spawn snapshots. No configuration changes are required.

<details>
<summary>По-русски</summary>

- На Minecraft 26.3 при выходе игроков сервер мог зависнуть на пять секунд и отключить параллельный трекер. Рабочий поток запрашивал у главного чанк для чтения биома, пока главный ждал рабочего. Теперь стоимость спавна по биому читает главный поток после сбора данных. Из-за этого пересчёт createState может занимать больше времени.
- При таймауте недоступные для повторного использования буферы остаются у незавершённой задачи. Счётчики областей используются повторно. Если работа помещается в одну задачу, главный поток выполняет её сам.
- Трекер VMP пропускает второй обход, когда уже обработал всех текущих участников. Устаревшие ссылки на трекеры и игроков освобождаются при снижении нагрузки. Проверки видимости и порядок действий сохранены.
- Сокращены выделения памяти при успешном завершении задач. Мод повторно использует массив номеров областей, хранит счётчики рядом с обработчиками и пропускает ненужные снимки для спавна. Менять настройки не требуется.

</details>

## 0.1.22 — 2026-12-24

- Classify entities in one pass. Cached type decisions include the reason counter. A single traversal of the passenger tree preserves player priority. Workers still check position, speed and border distance immediately before ticking.
- Removed the separate speed pass and its diagnostic JVM switch `rozb.threads.area.speedCheck`. The `fastLayouts` option still controls reuse of chunk layouts, now including the weighted order of areas.
- Use a direct lookup for a query contained in one representable section. Reuse sensor snapshots up to 4096 entries per thread while preserving stable distance ordering and nested queries.
- Separated config parsing, tracker timing, worker stack filtering, Ledger bindings and snapshot streaming from their callers. Centralized phase statistics and JVM property names.
- Verified 444 tests on each of MC 26.3 and 26.2 with both deployment config fixtures available. Local Fabric servers with VMP completed 1300 sprint ticks each without reported area violations. No network players participated.

<details>
<summary>По-русски</summary>

- Сущности распределяются за один проход. Вместе с правилом типа кэшируется счетчик причины. Дерево пассажиров обходится один раз с сохранением приоритета игрока. Перед тиком работник заново проверяет положение, скорость и расстояние до границы.
- Убран отдельный проход проверки скорости и его диагностический ключ JVM `rozb.threads.area.speedCheck`. Настройка `fastLayouts` по-прежнему управляет повторным использованием раскладки чанков. Вместе с ней сохраняется порядок выдачи областей.
- Для запроса в пределах одной представимой секции используется прямой поиск. Сенсоры повторно используют снимки до 4096 элементов на поток. Сохранены порядок при равных расстояниях и поддержка вложенных вызовов.
- В отдельные классы вынесены разбор конфига, замеры трекера, отбор стеков работников, подключение Ledger и потоковое чтение снимков. Объединены счетчики фаз и имена свойств JVM.
- На MC 26.3 и 26.2 прошло по 444 теста с обоими конфигами развертывания. Локальные Fabric-серверы с VMP выполнили по 1300 ускоренных тиков без зарегистрированных нарушений областей. Сетевых игроков не было.

</details>

## 0.1.21 — 2026-12-24

- **Defended `ChunkMap` tracking against foreign off-thread callers (`ChunkMapTrackingGuard`, `AreaChunkMapTrackingMixin`):**
  - Foreign off-thread calls to `ChunkMap.addEntity` / `ChunkMap.removeEntity` (for example, disconnect listeners running on Netty IO threads) are now cancelled on the caller thread and scheduled onto the main server thread via `server.execute(...)` (or dropped once the server has stopped), instead of only logging while mutating `ChunkMap.entityMap` and VMP's `tracker2ChunkPos`. Logging and `violation` reports remain capped by `MAX_REPORTS`.
- **Filtered Java 25 idle worker frames in `slowTick` snapshots (`DebugReporter`):**
  - Added `isIdleTopFrame()` checking both class and method name for `Object.wait` / `Object.wait0`, `Unsafe.park` / `LockSupport.park*`, and `Thread.sleep*` (`sleep0`, `sleepNanos0`), preventing idle waiting worker threads from appearing as busy in `slowTick` diagnostics.
- **Verification:**
  - Added `ChunkMapTrackingGuardTest.routesMainWorkerForeignAndStoppedThreads`, `DebugReportTest.idleTopFrameFilterMatchesJava25WaitParkSleepAndKeepsRealWork`, and `DebugReportTest.busyWorkersSkipsWaitingWorkerThread`.
  - Verified on MC 26.3 and MC 26.2 unit suites (434 tests each, 0 failures; 1 pre-existing skip).

<details>
<summary>По-русски</summary>

- **Защита трекера `ChunkMap` от чужих внепотоковых вызовов (`ChunkMapTrackingGuard`, `AreaChunkMapTrackingMixin`):**
  - Посторонние внепотоковые вызовы `ChunkMap.addEntity` / `ChunkMap.removeEntity` (например, обработчики отключения игрока из сетевого потока Netty IO) теперь отменяются в чужом потоке и переносятся на главный поток через `server.execute(...)` (либо отбрасываются после остановки сервера), а не просто логируются поверх одновременной мутации `ChunkMap.entityMap` и VMP `tracker2ChunkPos`. Логирование и отчёты `violation` по-прежнему ограничены `MAX_REPORTS`.
- **Фильтрация спящих рабочих потоков Java 25 в снимках `slowTick` (`DebugReporter`):**
  - Добавлен метод `isIdleTopFrame()`, проверяющий класс и имя метода для `Object.wait` / `Object.wait0`, `Unsafe.park` / `LockSupport.park*` и `Thread.sleep*` (`sleep0`, `sleepNanos0`), чтобы ожидающие рабочие потоки не попадали в диагностику как занятые.
- **Проверка:**
  - Добавлены юнит-тесты `ChunkMapTrackingGuardTest.routesMainWorkerForeignAndStoppedThreads`, `DebugReportTest.idleTopFrameFilterMatchesJava25WaitParkSleepAndKeepsRealWork` и `DebugReportTest.busyWorkersSkipsWaitingWorkerThread`.
  - Проверено юнит-тестами на MC 26.3 и MC 26.2 (по 434 теста, 0 падений; 1 существующий skip).

</details>

## 0.1.20 — 2026-12-21

- **Removed synchronous cache warm-up on player join (`InvRestoreCache`):**
  - `tryLoad()` no longer runs `Deflater` compression up to 512 KiB on the main thread when a player joins and no longer allocates compressed RAM chunks before any save actually occurs. It still records `committedDiskKeys` and `diskPrefixValid`, so subsequent append saves stream the existing prefix straight from disk on the background I/O thread without re-encoding old snapshots.
- **Autosave `other` timing breakdown (`SpreadSave`, `AutosaveServerMixin`):**
  - Split `saveAllChunks` / `saveEverything` timings previously lumped into `other` into separate counters: `worldData` (`saveDataTag`), `savedData` (`scheduleSave`), `scoreboard` (`storeToSaveDataIfDirty`), and `diskCheck` (`warnOnLowDiskSpace`), making unexpected autosave stalls easier to pinpoint in telemetry.
- **Verification:**
  - Updated `InvRestoreCacheTest` (`chunkedCompressionHandlesThousandsOfSnapshotsCompactlyAndReusesPrefix`, `largeLoadSkipsMainThreadWarmupAndUsesDiskPrefixOnSave`) and added `freshSaveChunkedCompressionHandlesThousandsOfSnapshotsCompactly` so both zero-warmup join loads and compact RAM chunk compression stay covered.
  - Updated `SpreadScheduleTest` (`formatAutoSavePlannedAndUnplanned`) and added `formatAutoSaveClampsOtherAtZeroAndBeginResetsCounters`.
  - Verified on MC 26.3 and MC 26.2 unit suites and on a live MC 26.3 server alongside Lithium, VMP, and C2ME.

<details>
<summary>По-русски</summary>

- **Убран синхронный прогрев кэша при входе игрока (`InvRestoreCache`):**
  - `tryLoad()` больше не сжимает до 512 КиБ снапшотов через `Deflater` на главном потоке в момент входа игрока и не занимает память под кэш до первого реального сохранения. При этом `committedDiskKeys` и `diskPrefixValid` по-прежнему заполняются, поэтому последующие сохранения дописывают существующий префикс поточно с диска в фоновом потоке без перекодирования старых снапшотов.
- **Расшифровка `other` в замере автосохранения (`SpreadSave`, `AutosaveServerMixin`):**
  - Время, которое раньше попадало в общий остаток `other`, разбито на отдельные счётчики: `worldData` (`saveDataTag`), `savedData` (`scheduleSave`), `scoreboard` (`storeToSaveDataIfDirty`) и `diskCheck` (`warnOnLowDiskSpace`).
- **Проверка:**
  - Обновлены тесты `InvRestoreCacheTest` и `SpreadScheduleTest`, добавлены `freshSaveChunkedCompressionHandlesThousandsOfSnapshotsCompactly` и `formatAutoSaveClampsOtherAtZeroAndBeginResetsCounters`.
  - Проверено юнит-тестами на MC 26.3 и MC 26.2 и на живом сервере MC 26.3 с Lithium, VMP и C2ME.

</details>

## 0.1.19 — 2026-12-20

- **End Crystal routed to main thread (`AreaEntities`):**
  - Added `EndCrystal` to the main-thread entity list in `AreaEntities.group()`. Unlike standard entities, `EndCrystal.tick()` does not call `super.tick()` and invokes `applyEffectsFromBlocks()` before `handlePortal()` within the same tick, so an End Crystal entering a portal could trigger cross-dimension portal search and `PoiManager` lookups off-thread before the `portalProcess != null` layout check ran (plus it can place fire in the End).
- **Test stability (`AreaPhaseTest`):**
  - Made `workExceptionStopsHandingOutAndBreaksPhase` deterministic with a `CountDownLatch` so the second worker cannot race through the remaining areas before the failing worker throws under heavy CI scheduling jitter.
- **Verification:**
  - Covered by new unit test `MainReasonsTest.endCrystalGoesToMainThread` on both MC 26.3 and MC 26.2, plus repeated `AreaPhaseTest` runs.
  - Verified on a live MC 26.3 server alongside Lithium, VMP, and C2ME under `strict` area-lock checks with End Crystals placed inside Nether portals across multiple areas.

<details>
<summary>По-русски</summary>

- **Кристалл Энда переведён на главный поток (`AreaEntities`):**
  - `EndCrystal` добавлен в список сущностей главного потока в `AreaEntities.group()`. В отличие от обычных сущностей, `EndCrystal.tick()` не вызывает `super.tick()` и выполняет `applyEffectsFromBlocks()` до `handlePortal()` в том же тике: при попадании кристалла в портал он успевал создать `portalProcess` и полезть искать/строить портал через `PoiManager` прямо из потока области мимо проверки `portalProcess != null` (плюс в Энде кристалл может ставить огонь).
- **Стабильность тестов (`AreaPhaseTest`):**
  - Тест `workExceptionStopsHandingOutAndBreaksPhase` сделан детерминированным через `CountDownLatch`, чтобы второй рабочий поток не успевал разобрать все остальные области под нагрузкой CI до выброса исключения.
- **Проверка:**
  - Покрыто новым юнит-тестом `MainReasonsTest.endCrystalGoesToMainThread` на MC 26.3 и MC 26.2 и повторными прогонами `AreaPhaseTest`.
  - Проверено на живом сервере MC 26.3 с Lithium, VMP и C2ME в режиме `strict` с кристаллами Энда внутри порталов Незера в нескольких областях.

</details>

## 0.1.18 — 2026-12-17

- **Collective death-drop thread-safety (`CollectiveDropCapture`, `AreaCollectiveDropsMixin`):**
  - Replaced `CollectiveFabricEvents`'s shared unsynchronized static `ArrayDeque<LivingEntity>` and `WeakHashMap<LivingEntity, ArrayList<ItemEntity>>` with per-thread `ThreadLocal` capture (`CollectiveDropCapture`), preventing cross-area `ArrayIndexOutOfBoundsException` / concurrent mutation crashes when mobs die in one area while items spawn in another (e.g., zombie gear pickup/swap). Automatically enabled when `collective` and Stage 2 are active.
- **`ChunkMap` tracking guard & diagnostic (`ChunkMapTrackingGuard`, `AreaChunkMapTrackingMixin`):**
  - Added a barrier-defer guard on `ChunkMap.addEntity` / `removeEntity` if called directly from an area worker thread bypassing `EntityCallbacks`, plus rate-limited stack logging and debug-report events (`MAX_REPORTS = 8`) when a foreign background thread mutates entity tracking off the server thread.
- **Verification:**
  - Covered by new unit tests (`CollectiveDropCaptureTest`, `ChunkMapTrackingGuardTest`) and `MixinTargetsTest` bytecode verification against Collective (`26.3.0-8.87` / `26.2.0-8.67`).
  - Verified on a live MC 26.3 server alongside Collective `8.87`, Lithium, VMP, and C2ME under `strict` area-lock checks during simultaneous combat death drops and zombie item swaps across separate areas.

<details>
<summary>По-русски</summary>

- **Потокобезопасный перехват дропа Collective (`CollectiveDropCapture`, `AreaCollectiveDropsMixin`):**
  - Переведены общие статические непотокобезопасные `ArrayDeque` и `WeakHashMap<..., ArrayList>` из `CollectiveFabricEvents` на `ThreadLocal` (`CollectiveDropCapture`): параллельная смерть моба в одной области и спавн предмета (например, подбор/смена экипировки зомби) в другой больше не бьют чужой список (`ArrayIndexOutOfBoundsException`). Включается автоматически при установленном `collective` и активном этапе 2.
- **Страховка и диагностика `ChunkMap` (`ChunkMapTrackingGuard`, `AreaChunkMapTrackingMixin`):**
  - На входе `ChunkMap.addEntity` и `removeEntity` прямой вызов из потока области (в обход `EntityCallbacks`) откладывается на барьер, а внепотоковый вызов из стороннего асинхронного потока логируется со стеком и отправляется в отчёт (лимит 8 раз за запуск).
- **Проверка:**
  - Покрыто юнит-тестами (`CollectiveDropCaptureTest`, `ChunkMapTrackingGuardTest`) и проверкой байткода `MixinTargetsTest` против `collective` на MC 26.3 и 26.2.
  - Проверено на живом сервере MC 26.3 вместе с `Collective 8.87`, Lithium, VMP и C2ME в режиме `strict` при одновременном дропе лута и подборе предметов зомби в разных областях.

</details>

## 0.1.17 — 2026-12-17

- **`Brain` flat behavior snapshot & fast sensor sorting (`BrainFlatSnapshot`, `AreaBrainMixin`, `AreaSensorSort`, `AreaNearestItemSensorMixin`, `AreaNearestLivingEntitySensorMixin`):**
  - Flattened `Brain.availableBehaviorsByPriority` into a lazy `[activity, behaviors[], ...]` array in `AreaBrainMixin`, removing nested `TreeMap → Map → LinkedHashSet` iterators during `startEachNonRunningBehavior` and `tickEachRunningBehavior` while preserving exact vanilla priority and insertion order. Automatically disabled when `lithium` is loaded to avoid colliding with Lithium's `ai.task.launch.BrainMixin`.
  - Replaced stream/TimSort allocations in `NearestItemSensor` and `NearestLivingEntitySensor` with a zero-allocation (up to 256 elements) thread-local snapshot and stable distance-key sorting (`AreaSensorSort` — insertion, bottom-up merge, and 8-bit LSD radix with canonicalized `Double.doubleToLongBits`), preserving exact vanilla tie-breaking order.
- **`fabric-per-player-spawns` compatibility (`PerPlayerCountTable`, `PerPlayerMobCountMapMixin`, `PerPlayerDistanceMapMixin`, `PerPlayerSpawnsBridge`):**
  - Added full Stage 2 and `createStateCache` compatibility for `fabric-per-player-spawns` (`3.2.2` on MC 26.3, `3.2.1` on MC 26.2): thread-safe `VarHandle`-backed `PerPlayerCountTable`, unlocked worker reads on `PlayerDistanceMap`, binding `SpawnState` area copies to the chunk manager and sharing global counts, resetting cached counts before `createState` reuse, and disabling `ThreadsConflicts` blocks on Stage 2 and `createStateCache`.
- **`InvRestoreCache` async drain fix (`InvRestoreCache`):**
  - Restored the `cleanExit` guard in `InvRestoreCache.drainSlot` so a worker thread exiting its `finally` block cannot clear `slot.scheduled` after waking `awaitUuid` and allowing a new write task to enqueue on the same slot.
- **Verification:**
  - Covered by new unit tests (`BrainFlatSnapshotTest`, `AreaSensorSortTest`, `PerPlayerCountTableTest`, and `InvRestoreCacheTest` drain race test) and `MixinTargetsTest` bytecode verification against both MC 26.3 (`perplayerspawns 3.2.2`) and MC 26.2 (`perplayerspawns 3.2.1`).
  - Verified on real MC 26.3 servers with and without Lithium and alongside `fabric-per-player-spawns 3.2.2` under `strict` area-lock checks.

<details>
<summary>По-русски</summary>

- **Плоский снимок `Brain` и быстрая сортировка сенсоров (`BrainFlatSnapshot`, `AreaBrainMixin`, `AreaSensorSort`, `AreaNearestItemSensorMixin`, `AreaNearestLivingEntitySensorMixin`):**
  - Карта поведений `Brain.availableBehaviorsByPriority` разворачивается в ленивый плоский массив `[activity, behaviors[], ...]` без вложенных итераторов в `startEachNonRunningBehavior` и `tickEachRunningBehavior` с сохранением точного ванильного порядка; при загруженном Lithium `AreaBrainMixin` автоматически отключается, не конфликтуя с `ai.task.launch.BrainMixin`.
  - В `NearestItemSensor` и `NearestLivingEntitySensor` ванильный `TimSort` и стримы заменены переиспользуемым буфером потока (до 256 кандидатов) и стабильной сортировкой (`AreaSensorSort`: вставки, слияние и 8-битный LSD radix по `Double.doubleToLongBits`), сохраняющей ванильный порядок при равных расстояниях.
- **Совместимость с `fabric-per-player-spawns` (`PerPlayerCountTable`, `PerPlayerMobCountMapMixin`, `PerPlayerDistanceMapMixin`, `PerPlayerSpawnsBridge`):**
  - Этап 2 и кэш `createState` теперь работают рядом с `fabric-per-player-spawns` (`3.2.2` для MC 26.3, `3.2.1` для MC 26.2): счётчики игроков вынесены в потокобезопасную таблицу на `VarHandle`, потоки областей читают карту расстояний без лишней блокировки, состояния областей привязываются к менеджеру чанков и делят таблицу мира, а кэш сбрасывает счётчики перед переиспользованием.
- **Фикс фоновой очереди `InvRestoreCache` (`InvRestoreCache`):**
  - Возвращён флаг `cleanExit` в `InvRestoreCache.drainSlot`, чтобы блок `finally` у завершающегося потока не сбрасывал `slot.scheduled` поверх новой задачи после пробуждения `awaitUuid`.
- **Проверка:**
  - Покрыто юнит-тестами (`BrainFlatSnapshotTest`, `AreaSensorSortTest`, `PerPlayerCountTableTest`, регрессионным тестом в `InvRestoreCacheTest`) и проверкой байткода `MixinTargetsTest` для MC 26.3 и 26.2.
  - Проверено на реальном сервере MC 26.3 с Lithium, без Lithium и с `fabric-per-player-spawns 3.2.2` в режиме `strict`.

</details>

## 0.1.16 — 2026-12-15

- **3×3 area-lock guards in `PathNavigation` (`AreaNavigationGuard`, `AreaPathNavigationMixin`):**
  - During `PathNavigation.recomputePath()`, mobs in the outer ring of the worker's 3×3 area lock (e.g., woken up via `sendBlockUpdated` on leaf decay or block updates) now defer via `hasDelayedRecomputation = true` instead of immediately constructing a `PathNavigationRegion` across the outer 3×3 boundary, and mobs outside the 3×3 lock are skipped. Mobs in the central 1×1 area still recompute immediately.
  - During `PathNavigation.getGroundY(Vec3)`, blocks below next-node positions outside the worker's 3×3 area lock are no longer read (`pos.y` is returned directly, matching `WaterBoundPathNavigation` / `AmphibiousPathNavigation`).
  - Covered by unit tests (`AreaNavigationGuardTest`) and verified under `strict` area-lock mode on the real-server stand.

<details>
<summary>По-русски</summary>

- **Защита замка 3×3 в `PathNavigation` (`AreaNavigationGuard`, `AreaPathNavigationMixin`):**
  - В `PathNavigation.recomputePath()` мобы из внешнего кольца замка 3×3 (например, при `sendBlockUpdated` от опадающей листвы или смены блоков) больше не строят `PathNavigationRegion` за границей замка — им выставляется отложенный пересчёт (`hasDelayedRecomputation = true`), чтобы путь пересчитался в тике их собственной области; мобы вне замка 3×3 пропускаются. Мобы в центральной области 1×1 по-прежнему пересчитывают путь сразу.
  - В `PathNavigation.getGroundY(Vec3)` чтение блока под точкой пути за пределами замка 3×3 заменено возвратом `pos.y`.
  - Покрыто юнит-тестами (`AreaNavigationGuardTest`) и проверено на стенде в режиме `strict`.

</details>

## 0.1.15 — 2026-12-13

- **Background NBT disk streaming in `InvRestoreCache` (`InvRestoreCache`):**
  - Removed all `Deflater` compression and >4 MiB tail re-encoding from the main server thread. `trySave` now encodes only newly appended snapshots to raw NBT bytes and hands a `WriteTask` to `rozb-threads-invrestore-io`.
  - Added streaming NBT prefix copy (`copyNbtSnapshotsPrefix`) on the background I/O thread so unchanged prefix snapshots on disk (`committedDiskKeys`) are copied directly from `invrestore.dat` with only the new tail appended.
  - Capped synchronous `tryLoad` RAM warm-up to 512 KiB raw while tracking all committed snapshot keys on disk so heavy players log in, autosave, and disconnect without main-thread stalls.
  - Covered by 5 new tests in `InvRestoreCacheTest` and the `features-stand.sh` stand test with an incompressible >4.5 MiB compressed `invrestore.dat`.

## 0.1.14 — 2026-12-13

- **Slow-tick diagnostics (`DebugReporter`, `DebugSender`, `ThreadsConfig`):**
  - The slow-tick snapshot threshold is now configurable: `debugReport.slowTickMillis` (default 500, was a fixed 5000) and `debugReport.slowAutosaveMillis` (default 2000), range 200–60000 ms. `debugReport.spoolMaxMegabytes` and `debugReport.spoolMaxDays` are accepted and validated.
  - The stall check now wakes every 250 ms instead of once per second, so ticks from 200 ms are actually caught.
  - A `slowTick` event also carries the stacks of up to two busy `rozb-threads-*` worker threads. During the area phase the main thread only waits, so its own stack never showed what was slow.
  - Covered by unit tests and by the real-server stand `slowtick-stand.sh` (4096 pigs in one spot, threshold 300 ms).

## 0.1.13 — 2026-12-10

- **Chunked prefix compression & offline-view isolation in `InvRestoreCache` (`InvRestoreCache`, `InvRestoreJoinMixin`):**
  - Switched `InvRestoreCache` from per-snapshot `IdentityHashMap<Snapshot, byte[]>` entries to immutable prefix chunks (up to 64 KiB raw NBT / 256 snapshots per raw-deflate chunk) keyed only by snapshot `id` strings, eliminating all strong heap references to `Snapshot`, `SnapshotItems`, `ItemStack`, and `CompoundTag` objects while compressing tens of thousands of snapshots ~15× smaller than standalone single-item deflates.
  - Added automatic tail compaction (32+ small chunks `< 2 KiB` merged into one compressed chunk) and retained the fitting prefix when a player exceeds the 4 MiB cache budget instead of zeroing the cache and re-encoding every snapshot from scratch on each save.
  - Added `InvRestoreJoinMixin` (`PlayerList.placeNewPlayer`) and online checks so offline lookups (`/invrestore list`) bypass the byte/LRU cache and never retain offloaded snapshots in memory.
- **Safer SQLite native memory limits in `LedgerOptim` (`LedgerOptim`):**
  - Reduced `SQLiteDataSource` native page cache from 32 MiB (`-32768`) to 8 MiB (`-8192`) and stopped forcing `temp_store=MEMORY` so large queries do not push container RSS beyond `-Xmx`.
- **Telemetry registration order & `rozb-playersave` conflict guard (`RozbThreads`, `ThreadsConflicts`):**
  - Registered `registerSpreadSave` before `registerDebugReport` so `activeStages.autosaveAsyncFiles` accurately reflects the active offload queue at startup.
  - Added `rozb_playersave` conflict detection alongside `d2save` so `autosave.asyncFiles` automatically steps aside when `rozb-playersave` is installed.

<details>
<summary>По-русски</summary>

- **Чанковое префиксное сжатие и изоляция оффлайн-просмотров в `InvRestoreCache` (`InvRestoreCache`, `InvRestoreJoinMixin`):**
  - Вместо `IdentityHashMap<Snapshot, byte[]>` с индивидуальным сжатием каждого снапшота кэш переведён на неизменяемые чанки (до 64 КиБ сырого NBT / 256 снапшотов на чанк), хранящие только строковые `id`: из кучи полностью убраны сильные ссылки на `Snapshot`, `ItemStack` и `CompoundTag`, а десятки тысяч снапшотов занимают в ~15 раз меньше памяти за счёт общего словаря deflate.
  - Добавлена автоматическая компактизация длинного хвоста мелких чанков (`>= 32` чанков до 2 КиБ) и удержание префикса при выходе за лимит 4 МиБ (больше нет сброса кэша в ноль и перекодировки всех старых снапшотов с нуля при каждом автосейве).
  - Добавлен `InvRestoreJoinMixin` на `PlayerList.placeNewPlayer` и проверка онлайна: оффлайн-просмотры (`/invrestore list`) больше не заполняют кэш.
- **Безопасные лимиты нативной памяти SQLite в `LedgerOptim`:**
  - Уменьшен `cache_size` SQLite с 32 МиБ (`-32768`) до 8 МиБ (`-8192`) и убрано принудительное `temp_store=MEMORY`, чтобы не раздувать нативный RSS сверх `-Xmx`.
- **Порядок старта телеметрии и защита от конфликта с `rozb-playersave` (`RozbThreads`, `ThreadsConflicts`):**
  - `registerSpreadSave` теперь регистрируется до `registerDebugReport`, чтобы `autosaveAsyncFiles` корректно отображался в стартовой сводке.
  - При загруженном `rozb_playersave` опция `autosave.asyncFiles` автоматически отключается, как для `d2save`.

</details>

## 0.1.12 — 2026-12-10

- **Carpet TIS Addition main-thread loggers & serial-mode chat warning (`AreaCarpet`, `AreaSerial`, `RozbThreads`):**
  - Removed main-thread-only Carpet TIS Addition loggers (`__mobcapsLocal`, `__phantom`, `__wanderingTrader`) from `AreaCarpet.TIS`: `/log mobcapsLocal` only runs on the main thread during `createState` and `HUDController.update_hud`, while `phantom` and `wanderingTrader` only hook custom spawners that already execute on the main thread after the area phase.
  - Added `AreaSerial.listener(...)` and an in-game chat broadcast to all online players whenever the area phase falls back to single-threaded serial mode (naming the active counter/logger) and when parallel area execution resumes.

<details>
<summary>По-русски</summary>

- **Логгеры Carpet TIS Addition на главном потоке и предупреждение в чат (`AreaCarpet`, `AreaSerial`, `RozbThreads`):**
  - Из `AreaCarpet.TIS` исключены безопасные логгеры главного потока (`__mobcapsLocal`, `__phantom`, `__wanderingTrader`): `/log mobcapsLocal` работает только в `createState` и `HUDController.update_hud` на главном потоке, а `phantom` и `wanderingTrader` хукают только особые спавнеры (`tickCustomSpawners`), которые уже идут на главном потоке после фазы областей.
  - Добавлен слушатель `AreaSerial.listener(...)` и оповещение в чат всем онлайн-игрокам при переходе фазы областей в один поток (с указанием причины/команды) и при возврате в многопоточный режим.

</details>

## 0.1.11 — 2026-12-10

- **Fix `InvRestoreCache` heap exhaustion (`InvRestoreCache`, `InvRestorePlayerListMixin`):**
  - Replaced retained in-heap `CompoundTag` trees per cached `Snapshot` with compact raw-deflate `byte[]` payloads and streaming GZIP assembly directly on the background `rozb-threads-invrestore-io` writer thread (never assembling a giant merged `CompoundTag` on the heap).
  - Enforced hard memory budgets (32 MiB total across the server, 4 MiB per player) with LRU eviction; players exceeding the budget keep dirty-skip and async writes active without occupying tag cache RAM.
  - Added immediate cache eviction on disconnect (`PlayerList.remove` via `InvRestorePlayerListMixin`, priority 1100) and before player `load`, so fast relogs do not stack duplicate snapshot histories in memory.
  - Stopped catching `Error` / `OutOfMemoryError` in `tryLoad`, `trySave`, and `writeSync`, preventing duplicate vanilla loads under memory exhaustion, and added cached RAM / eviction counters to `/threads`.

<details>
<summary>По-русски</summary>

- **Исправлено раздувание кучи в `InvRestoreCache` (`InvRestoreCache`, `InvRestorePlayerListMixin`):**
  - Вместо хранения распакованных деревьев `CompoundTag` по каждому снапшоту кэш теперь держит компактные raw-deflate массивы `byte[]`, а фоновый поток `rozb-threads-invrestore-io` собирает `invrestore.dat` потоково прямо в `GZIPOutputStream` без аллокации общего `CompoundTag` в куче.
  - Введены жёсткие лимиты памяти (32 МиБ на весь кэш и 4 МиБ на игрока) с вытеснением по LRU; при превышении лимита у игрока продолжают работать dirty-пропуск неизменённых автосейвов и фоновая запись.
  - Добавлена немедленная очистка кэша при выходе игрока (`InvRestorePlayerListMixin` на `PlayerList.remove`, priority 1100) и перед `load`, чтобы быстрые перезаходы не дублировали историю снапшотов в памяти.
  - Перехватчики `tryLoad` / `trySave` и `writeSync` больше не глотают `Error` / `OutOfMemoryError` (исключён повторный запуск ванильной загрузки на пустой куче), а в `/threads` показан объём памяти кэша и число сбросов по лимиту.

</details>

## 0.1.10 — 2026-12-09

- **Route `Display` entities and custom subclasses of vanilla entities to the main thread (`AreaEntities`):**
  - Routes all `Display` entities (`text_display`, `item_display`, `block_display`) to the main thread: vanilla `Display.tick()` does almost no server-side work, whereas mods (such as nameplate/hologram mods) commonly subclass `TextDisplay` and call `setPos(...)` to follow players across 3×3 area lock boundaries.
  - Also routes any entity subclass outside `net.minecraft.*` (custom subclasses registered under a vanilla `EntityType`, which previously bypassed the `namespace != "minecraft"` check) to the main thread.

<details>
<summary>По-русски</summary>

- **Перевод `Display`-сущностей и сторонних подклассов ванильных сущностей на главный поток (`AreaEntities`):**
  - Все `Display` (`text_display`, `item_display`, `block_display`) теперь тикаются на главном потоке: на сервере ванильный `Display.tick()` почти пустой, зато моды табличек и голограмм (например `Nameplates`) часто наследуют `TextDisplay` и двигают его из `tick()` за игроком через границу замка 3×3.
  - Заодно на главный поток уходят любые подклассы сущностей с пакетом вне `net.minecraft.*` — сторонние моды могут регистрировать свой класс под ванильным `EntityType`, из-за чего прежняя проверка по namespace типа их пропускала.

</details>

## 0.1.9 — 2026-12-09

- **Async disk writes for player and level autosave files (`autosave.asyncFiles`, `AsyncSave`, `AutosavePlayerDataMixin`, `AutosaveLevelStorageMixin`):**
  - Offloads GZIP NBT compression (`NbtIo.writeCompressed`) and atomic file replacement (`Util.safeReplaceFile`) for player `<uuid>.dat` and world `level.dat` writes onto a single bounded FIFO I/O thread (`rozb-threads-autosave-io`, capacity 128) during scheduled autosaves and `spreadPlayers` steps.
  - Wraps the underlying file operations rather than skipping `PlayerDataStorage.save`, so third-party `@Inject` hooks (such as `essential_commands`) continue to execute normally without losing data.
  - Inserts synchronous `drain()` barriers before player `load`/`backup`, `level.dat` reads/edits/backups/close, `/save-all`, manual/unscheduled saves, server shutdown (`stopServer` / `SERVER_STOPPED`), and the next scheduled autosave; falls back to synchronous vanilla writes until restart on the first disk write error.
  - Automatically backs off (`autosave.asyncFiles: false`) if the standalone `d2save` mod is present (`ThreadsConflicts`), and reports status via `/threads` and `activeStages.autosaveAsyncFiles`.

<details>
<summary>По-русски</summary>

- **Фоновая запись файлов игроков и `level.dat` при автосохранении (`autosave.asyncFiles`, `AsyncSave`, `AutosavePlayerDataMixin`, `AutosaveLevelStorageMixin`):**
  - Уносит сжатие GZIP (`NbtIo.writeCompressed`) и атомарную замену (`Util.safeReplaceFile`) для файлов `<uuid>.dat` игроков и `level.dat` мира в единый ограниченный FIFO-поток (`rozb-threads-autosave-io`, ёмкость 128) во время планового автосохранения и порций `spreadPlayers`.
  - Перехватывает только сами файловые операции, не отменяя `PlayerDataStorage.save` — благодаря этому все `@Inject` чужих модов (например `essential_commands`) продолжают срабатывать штатно.
  - Ставит синхронные барьеры `drain()` перед загрузкой/бэкапом игрока, чтением/правкой/бэкапом/закрытием `level.dat`, ручным `/save-all`, неплановыми сохранениями, остановкой сервера и следующим автосохранением; при первой ошибке записи на диск до перезапуска переходит в синхронный режим.
  - При установленном отдельном моде `d2save` автоматически уступает ему и отключает `asyncFiles` (`ThreadsConflicts`), а состояние показывает в `/threads` и `activeStages.autosaveAsyncFiles`.

</details>

## 0.1.8 — 2026-12-08

- **Targeted optimizations for `ledger` (`stages.cheap.ledgerFastLog`, `LedgerOptim`, `mixin.ledger.*`):**
  - Hooks Ledger classes only when `ledger` is loaded (no compile-time dependency, zero schema/format changes).
  - **`BlockState` property cache (`LedgerNbtUtilsMixin`):** checks `state == state.getBlock().defaultBlockState()` before calling `NbtUtils.writeBlockState` (skipping unnecessary `CompoundTag` allocations on default states including air) and caches non-default state property tags in memory.
  - **Cached O(1) blacklist & early listener cut-off (`LedgerActionQueueMixin`, `Ledger*ListenerMixin`):** caches `ledger.toml` blacklists as `Set`s (2 s TTL so live config reloads keep working), parses `@player` entries once without per-action string allocations, and rejects blacklisted events at listener heads before `ActionFactory` serializes entity/container/shulker NBT on the main thread.
  - **SQLite PRAGMA tuning (`LedgerDatabaseMixin`):** sets `synchronous=NORMAL`, `cache_size=-32768` (32 MiB), `temp_store=MEMORY`, and `busy_timeout=5000` on Ledger's built-in `SQLiteDataSource` alongside its existing WAL mode.

<details>
<summary>По-русски</summary>

- **Точечные оптимизации мода `ledger` (`stages.cheap.ledgerFastLog`, `LedgerOptim`, `mixin.ledger.*`):**
  - Встраиваются только при загруженном `ledger` (без зависимости при сборке и без изменения схемы БД).
  - **Кэш свойств `BlockState` (`LedgerNbtUtilsMixin`):** отсекает дефолтные состояния (включая воздух) до вызова `NbtUtils.writeBlockState`, а недефолтные теги свойств кэширует в памяти.
  - **Кэшированный O(1) чёрный список и ранняя отсечка (`LedgerActionQueueMixin`, `Ledger*ListenerMixin`):** кэширует чёрные списки `ledger.toml` в `Set` (TTL 2 с для совместимости с live-перезагрузкой конфига), заранее разбирает `@ник` без аллокаций и отбрасывает запрещённые события на входе слушателей — до вызова `ActionFactory` и сериализации NBT сущностей, сундуков и шалкеров на главном потоке.
  - **PRAGMA-тюнинг SQLite (`LedgerDatabaseMixin`):** добавляет `synchronous=NORMAL`, `cache_size=-32768` (32 МиБ), `temp_store=MEMORY` и `busy_timeout=5000` на встроенный `SQLiteDataSource` поверх его WAL-режима.

</details>

## 0.1.7 — 2026-12-08

- **Incremental cache & async GZIP saving for `invrestore` (`stages.cheap.invRestoreCache`, `InvRestoreCache`, `InvRestoreStorageMixin`):**
  - Hooks `eu.pb4.playerdata.api.storage.NbtCodecDataStorage.save`/`load` when `invrestore` is installed and runtime layout checks pass (no compile-time dependency, zero change to the on-disk `invrestore.dat` format).
  - **Dirty skip:** skips `save()` on 5-minute autosaves when `format`, list size, and last snapshot haven't changed (PlayerDataAPI has no built-in dirty flag).
  - **Per-snapshot NBT tag cache (`WeakIdentityKey`):** encodes each `Snapshot` through `Codec` once and reuses its immutable NBT `Tag` across subsequent saves, so adding a new snapshot no longer re-encodes the entire player history on the main thread.
  - **Async atomic write:** offloads GZIP compression (`NbtIo.writeCompressed`) and atomic file replacement to a dedicated `rozb-threads-invrestore-io` daemon thread with per-UUID coalescing, barrier before `load`/delete, and full flush on `SERVER_STOPPED`.

<details>
<summary>По-русски</summary>

- **Инкрементальный кэш и фоновая GZIP-запись для `invrestore` (`stages.cheap.invRestoreCache`, `InvRestoreCache`, `InvRestoreStorageMixin`):**
  - Встраивается в `eu.pb4.playerdata.api.storage.NbtCodecDataStorage.save`/`load`, только если загружен `invrestore` и при старте сошлись сигнатуры (без зависимости при сборке и без изменения формата `invrestore.dat`).
  - **Пропуск без изменений (dirty check):** пропускает `save()` на 5-минутных автосейвах, если `format`, размер списка и последний снапшот не менялись (у PlayerDataAPI нет флага изменений).
  - **Кэш NBT-тегов снапшотов (`WeakIdentityKey`):** прогоняет каждый `Snapshot` через `Codec` один раз и переиспользует готовый `Tag`, так что при добавлении нового снапшота на главном потоке не перекодируется вся история игрока.
  - **Фоновая атомарная запись:** сжатие GZIP (`NbtIo.writeCompressed`) и атомарная замена файла унесены в поток `rozb-threads-invrestore-io` со схлопыванием по UUID, барьером перед `load`/удалением и полным сбросом при остановке сервера (`SERVER_STOPPED`).

</details>

## 0.1.6 — 2026-12-08

- **Spread entity-chunk and player saves during scheduled autosave (`AutosaveEntityManagerMixin`, `AutosavePlayerListMixin`, `SpreadPlayers`, `SpreadSave`):**
  - Extends `autosave.spread` beyond block chunks to `PersistentEntitySectionManager.autoSave()` (`autosave.spreadEntities`, default `true`) and `PlayerList.saveAll()` (`autosave.spreadPlayers`, default `true`). Both share the `10 ms` per-tick `SpreadSave` budget and spread evenly across `spreadSeconds` (`30 s` by default).
  - `/save-all`, chunk unloads, player disconnects (`remove`), and server shutdown (`close`/`saveAll`) still save immediately and clear any pending spread queue. `/save-off` / `/save-on` pauses the schedules and shifts deadlines identically to chunk saving.
  - Updated `debugReport` `autosave` events with queued entity-chunk and player counts, and `static.activeStages` with `autosaveSpreadEntities` / `autosaveSpreadPlayers`.

<details>
<summary>По-русски</summary>

- **Растяжка автосохранения чанков сущностей и данных игроков (`AutosaveEntityManagerMixin`, `AutosavePlayerListMixin`, `SpreadPlayers`, `SpreadSave`):**
  - Вслед за чанками блоков и POI плановое автосохранение теперь растягивает `PersistentEntitySectionManager.autoSave()` (`autosave.spreadEntities`, по умолчанию `true`) и `PlayerList.saveAll()` (`autosave.spreadPlayers`, по умолчанию `true`) в пределах общего бюджета `10 мс` на тик и срока `spreadSeconds` (`30 с` по умолчанию).
  - `/save-all`, выгрузка чанка, выход игрока (`remove`) и штатная остановка сервера по-прежнему сохраняют всё сразу и снимают недописанную очередь. Пауза `/save-off` / `/save-on` останавливает расписание и сдвигает срок так же, как для чанков блоков.
  - В события `autosave` в `debugReport` добавлены счётчики чанков сущностей и игроков, а в `static.activeStages` — флаги `autosaveSpreadEntities` и `autosaveSpreadPlayers`.

</details>

## 0.1.5 — 2026-12-08

- **Fix `Vex` 3×3 lock violation on distant `boundOrigin` (`AreaEntities`):** route `Vex` entities whose `boundOrigin`
  (plus the 7-block check radius in `VexRandomMoveGoal`) lies outside the current area's 3×3 lock to the main thread.
- **Filter concurrent GC cycles in `TickStats.jvmGc()`:** exclude `* Cycles` (ZGC/Shenandoah) and `*Concurrent*` (G1)
  beans so summary `gc` metrics only count stop-the-world pauses.
- **Per-stage timing inside `MinecraftServer.autoSave()` (`AutosaveServerMixin`, `AutosaveLevelMixin`, `SpreadSave`):**
  breaks down each `autosave` event into `players`, `levelData`, `chunks` (with `startSpread`), `entities`, and `other`.
- **Lower `slowTick` threshold during `autoSave`:** captures an anonymized main-thread stack snapshot at `>= 2 s`
  while `autoSave` is running (`>= 5 s` for regular ticks).

<details>
<summary>По-русски</summary>

- **Закрыто нарушение замка 3×3 у `Vex` с далёкой привязкой (`AreaEntities`):** если `boundOrigin` досаждателя (с
  радиусом проверки ±7 блоков в `VexRandomMoveGoal`) выходит за пределы замка 3×3 текущей области — улетел или прошёл
  через портал, — такой `Vex` тикает на главном потоке.
- **Фильтр фоновых циклов GC в `TickStats.jvmGc()`:** из счётчика сборок исключены `* Cycles` (ZGC/Shenandoah) и
  `*Concurrent*` (G1), чтобы метрика `gc` в сводках отражала только стоп-мир паузы.
- **Пошаговая разбивка времени внутри `MinecraftServer.autoSave()` (`AutosaveServerMixin`, `AutosaveLevelMixin`,
  `SpreadSave`):** событие `autosave` теперь показывает вклад `players`, `levelData`, `chunks` (и `startSpread`),
  `entities` и `other`.
- **Порог снимка стека `slowTick` внутри `autoSave` снижен до 2 с** (для обычных тиков остаётся 5 с).

</details>

## 0.1.4 — 2026-12-06

- **Spread autosave POI flushing:** moved `poiManager.flush(pos)` from the initial `startSpread()` scan into each
  per-tick `spreadStep()` right before `saveChunkIfNeeded`, eliminating the first-tick burst of POI flushes and keeping
  POI writes aligned with chunk writes on crash.
- **Richer anonymized diagnostics in `debugReport` (schema v1 compatible):**
  - **Autosave timing (`autosave` events):** records total `MinecraftServer.autoSave()` duration alongside
    `startSpread` time, queued chunk/world counts, and `SpreadSave.late` deadline overruns.
  - **GC pause delta per 30 s summary (`gc: {count, ms}`):** sampled via `GarbageCollectorMXBean` to separate GC pauses
    from tick/IO stalls.
  - **Slow-tick stack snapshots (`slowTick`):** captures a single scrubbed main-thread stack trace when a tick exceeds
    5 s (with a 60 s cooldown and `(autoSave)` context tag, without triggering a crash batch).
  - **Actual active stages (`static.activeStages`):** reports which stages actually enabled after mixin/VMP/conflict
    checks (`entities`, `chunks`, `tracker`, `autosaveSpread`, `vmp`).
  - **Less noise in `mainFallback`:** filters out fallback kinds costing `< 0.2 ms/tick` (e.g. a couple of portal
    chunk-loader minecarts) and includes average `ms/tick` in the event message.

<details>
<summary>По-русски</summary>

- **Сброс POI в растянутом автосохранении:** `poiManager.flush(pos)` перенесён из начального прохода `startSpread()` в
  порции `spreadStep()` прямо перед `saveChunkIfNeeded` — убран залповый сброс POI в первый тик автосохранения, а при
  аварийном падении POI не опережают блоки.
- **Улучшенная обезличенная диагностика в `debugReport` (совместима со схемой 1):**
  - **Замеры автосохранения (события `autosave`):** фиксируется полное время `MinecraftServer.autoSave()`, вклад
    `startSpread`, число чанков/миров и случаи опоздания `SpreadSave.late`.
  - **Дельта сборок мусора в сводках (`gc: {count, ms}`):** снимается через `GarbageCollectorMXBean` раз в 30 с, чтобы
    отличать паузы GC от дисковых/модовых фризов.
  - **Снимок стека долгого тика (`slowTick`):** при тике дольше 5 с снимает один обезличенный стек главного потока
    (с перерывом 60 с и пометкой `(autoSave)`, без отправки пачки сбоя).
  - **Фактически активные этапы (`static.activeStages`):** показывает, что реально включилось после проверки миксинов,
    VMP и конфликтов (`entities`, `chunks`, `tracker`, `autosaveSpread`, `vmp`).
  - **Меньше шума в `mainFallback`:** отбрасывает виды откатов дешевле `0,2 мс/тик` (например, пару вагонеток в
    портальных чанк-лоадерах) и добавляет средние `мс/тик` прямо в текст события.

</details>

## 0.1.3 — 2026-12-06

- **Bitmask & column-index optimizations (100% vanilla behavior preserved):**
  - **Chunk random-tick section bitmask (`AreaTickMask`):** caches which `LevelChunkSection`s need random ticks in a
    single `long` bitmask on `LevelChunk` (lazily computed, updated incrementally in `setBlockState`), skipping L3
    cache misses on 16–20 empty/stone sections per chunk in `ServerLevel.tickChunk` while keeping Lithium's inner
    section random-ticking intact. Zero allocations inside the loop (mask passed via worker primitives).
  - **Bitmask flag checks in `GoalSelector` (`AreaGoalFlags`):** caches `Goal.Flag` bitmasks on `Goal`/`WrappedGoal`
    and `disabledFlags` on `GoalSelector`, replacing `EnumSet` iterator loops in `goalContainsAnyFlags` and
    `goalCanBeReplacedForAllFlags` with single-instruction bit ops while keeping vanilla `EnumSet`/`EnumMap` in sync.
  - **Lock-free per-column section index (`SectionColumnMask`) in `EntitySectionStorage`:** replaces
    `ConcurrentSkipListSet.subSet` scans in `forEachAccessibleNonEmptySection` for boxes up to 16×16 chunks with a
    zero-allocation `long` bitmask of populated `sectionY` values per chunk column in exact vanilla `SectionPos.asLong`
    order.
  - **Measured A/B impact vs `v0.1.2` (90 network bots, 16 GiB heap, 8 threads):** `isRandomlyTicking*` samples
    805 → 0 (10× cheaper section check), `forEachAccessibleNonEmptySection` −14.5% CPU, remaining `Long` boxing −83%,
    `SkipList`/`EnumSet` allocations −78%, total G1 pause time −11.6% (21.1 → 18.7 s), 0 lock violations.

<details>
<summary>По-русски</summary>

- **Оптимизации по мотивам Paper/Moonrise (100% ванильные правила сохранены):**
  - **Битовая маска тикающих секций на `LevelChunk` (`AreaTickMask`):** хранит в одном `long`, каким секциям чанка нужны случайные тики (вычисляется лениво, поддерживается при `setBlockState`), убирая 16–20 промахов кэша L3 по пустым и каменным секциям в `ServerLevel.tickChunk` без конфликта с Lithium. Ноль аллокаций в цикле.
  - **Битовая маска флагов в `GoalSelector` (`AreaGoalFlags`, идея Paper 0018):** кэширует флаги `Goal.Flag` в `long` на `Goal`/`WrappedGoal` и `disabledFlags` на `GoalSelector`, заменяя обходы `EnumSet.iterator()` в `goalContainsAnyFlags` и `goalCanBeReplacedForAllFlags` битовыми операциями при полной синхронности с ванильными коллекциями.
  - **Прямой индекс колонок секций (`SectionColumnMask`) в `EntitySectionStorage`:** заменяет обход `ConcurrentSkipListSet.subSet` в `forEachAccessibleNonEmptySection` (для коробок до 16×16 чанков) на lock-free `long`-маску непустых `sectionY` по колонкам чанков без аллокаций и в точном ванильном порядке `SectionPos.asLong`.
  - **Парный A/B-замер против `v0.1.2` (90 сетевых ботов, 16 ГБ, 8 потоков):** сэмплы `isRandomlyTicking*` `805 → 0` (проверка секций дешевле в 10×), `forEachAccessibleNonEmptySection` −14,5% CPU, остаточный боксинг `Long` −83%, аллокации `SkipList`/`EnumSet` −78%, сумма пауз G1 −11,6% (`21,1 → 18,7 с`), 0 нарушений замка.

</details>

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

<details>
<summary>По-русски</summary>

#### Настройки и совместимость
- **Отладочная отправка теперь выключена по умолчанию (`debugReport.enabled: false`).** При включении без явного `serverName` случайный идентификатор `auto-xxxxxxxx` сохраняется в отдельный файл `config/rozb_threads/.instance-id`, а `config.json` мод больше не перезаписывает.
- **Опциональный ванильный общий лимит мобов (`globalMobCap`, по умолчанию `false`).** При включении дополнительно включает общий лимит на мир (`maxPerChunk * spawnableChunks / 289`) поверх лимитов областей и игроков.
- **Проверка совместимости с VMP по байткоду.** Этап 1 больше не отключается только из-за другой строки версии VMP: если все нужные классы, методы и миксины VMP совпадают, этап трекера включается с предупреждением (`-Drozb.threads.tracker.strictVmpVersion=true` возвращает строгую проверку версии).
- **Примечание к растянутому автосохранению.** В `autosave._note` конфига и в логе запуска явно указано, что размазывание сохранения по `spreadSeconds` увеличивает окно возможной потери блоков при аварийном падении.

#### Производительность и память
- **Меньше аллокаций на тик и нагрузки на GC.** Пулинг корзин сущностей областей, плоские CSR-массивы в `AreaLayout` вместо сотен временных списков, индексированные буферы фазы чанков и переиспользуемые слоты `SendBuffer` в трекере.
- **Кэш скорости сущностей (`AreaSpeedCache`).** Кэширует максимальную скорость на `AttributeMap` без лишних аллокаций `AttributeInstance` дважды за тик; сбрасывается при смене атрибутов.
- **Ускорение staging-прохода трекера.** Плоские массивы игроков, раннее отсечение по дистанции до проверки `seenBy` и прогон неизменённых staging-трекеров в пуле с сохранением порядка отправки VMP.
- **Ускорение пропуска спавна.** Переиспользуемые буферы на поток и единый снимок игроков и счётчиков мобов один раз на фазу чанков.
- **Парный A/B-замер (8 потоков, сетевые боты):**
  - Куча 16 ГБ, 90 ботов: трекер −10% (`seq` −26%, `staging` −35%), P95 −2,7 мс, P99 −7,3 мс, откаты сущностей −4,3×.
  - Куча 10 ГБ, 85 ботов: P50 −2,0 мс, P95 −5,6 мс, P99 −42,7 мс (−28%), полных сборок GC `13 → 7` (−46%), сумма пауз GC `40,5 → 26,2 с` (−35%), живая куча −203 МиБ.

</details>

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

<details>
<summary>По-русски</summary>

Первый публичный релиз **rozb-threads** — серверного мода для Fabric под Minecraft 26.3 и 26.2 (отдельные jar из общих исходников через `mc.gradle`), Fabric Loader 0.19.3+, Fabric API 0.154.2+, Java 25+. Клиентам мод не нужен.

- **Этап 0 — дешёвые кэши.** Состояние естественного спавна считается раз в 2 тика вместо каждого тика; права Axiom кэшируются на 1 секунду (если Axiom установлен).
- **Этап 1 — параллельный трекер сущностей.** Проход «кто кого видит» поверх VMP идёт в пуле потоков; пакеты по-прежнему отправляет главный поток в ванильном порядке (режим `compute`). Нужен VMP `0.2.0+beta.7.238+26.3` (26.3) или `0.2.0+beta.7.236+26.2` (26.2).
- **Этап 2 — области (8×8 чанков).** Мобы, предметы, транспорт, TNT, естественный спавн и случайные тики разных областей считаются одновременно на нескольких ядрах с замком 3×3 области. Всё, что уходит дальше (дальние телепорты, крупные взрывы, дальние POI, достижения, статистика), переносится на главный поток на барьере. Игроки, снаряды и неванильные сущности остаются на главном потоке.
- **Растянутое автосохранение.** Изменённые чанки сохраняются равномерно за 30 секунд вместо одного тика со скачком.
- **Исправления VMP.** `fixes.vmpGhostViewers` (включено): уходящий игрок снимается со всех трекеров. `fixes.vmpFarSync` (выключено, опытное): пересинхронизация позиций сущностей за дальностью симуляции.
- **Совместимость.** Потокобезопасные обёртки для Lithium, C2ME, Alternate Current, lazy-ai, Ledger и счётчиков Carpet; обработчики событий Fabric API незнакомых модов идут под общим замком. Async, Fabrolia, Moonrise и fabric-per-player-spawns определяются автоматически, конфликтующие части отключаются.
- **Статус, страховки и тесты.** `/threads` показывает активные этапы, время фаз и счётчики нарушений. При сбое фазу доделывает главный поток, а этап выключается до перезапуска. Каждая часть отключается в `config/rozb_threads/config.json`. `MixinTargetsTest` сверяет цели всех миксинов с байткодом Minecraft и VMP на 26.3 и 26.2.
- **Режим «только статистика» (`statsOnly`).** Замеряет базовые тики, сущности и игроков без установки миксинов мода.
- **Отладочная отправка (`debugReport`, включена по умолчанию, отключается через `"debugReport": {"enabled": false}`).** Анонимные сводки тиков и сбоев под случайным именем `auto-xxxxxxxx`; MOTD, домены, ники, UUID, IP и пути в флагах JVM не отправляются.

</details>
