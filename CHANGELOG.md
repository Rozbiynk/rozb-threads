# Changelog

## 0.1.0 — first public release

Minecraft 26.3, Fabric Loader 0.19.3+, Fabric API 0.154.2+, Java 25+. Server-side only.

- **Stage 0 — cheap caches.** The natural spawn state is computed every 2 ticks instead of every tick; Axiom
  permission checks are cached for 1 second (only when Axiom is installed).
- **Stage 1 — parallel entity tracker.** The "who sees whom" pass of VMP's tracker runs on a thread pool; packets are
  still sent from the main thread in the original order (`compute` mode). Requires VMP 0.2.0+beta.7.238+26.3.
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
- **Status and safety.** `/threads` shows what is enabled, phase timings and violation counters. A failed phase is
  finished by the main thread and the stage is switched off until restart. Every part has its own switch in
  `config/rozb_threads/config.json`.
- **Optional debug report mode** (off by default): periodic anonymised batches of tick timings and failures to a
  configurable HTTPS endpoint.
