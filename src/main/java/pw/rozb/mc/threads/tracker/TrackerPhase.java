package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.maps.AreaMap;
import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import pw.rozb.mc.threads.PhaseTimer;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsConfig;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.mixin.tracker.TrackerChunkMapAccess;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.util.function.Predicate;

/**
 * Фаза трекера одного мира (этап 1) поверх трекера VMP ({@code NearbyEntityTracking.tick0}, версия
 * {@value TrackerRuntime#VMP_VERSION}). Координирует шаг 0 ({@link TrackerSlots}), шаг 1 ({@link TrackerVisibility}),
 * шаг 2 тика трекеров в пуле ({@link TrackerPoolTick}), проигрывание ({@link TrackerReplay}) и последовательный откат
 * ({@link VmpSequentialFallback}).
 */
public final class TrackerPhase {
	private final TrackerNearbyAccess acc;
	private final ServerLevel level;
	private final ChunkMap chunkMap;
	private final TrackerTimings times;
	private final TrackerCheck check;
	private final TrackerSlots slots = new TrackerSlots();
	private final TrackerVisibility vis;
	private final TrackerPoolTick poolTick = new TrackerPoolTick();
	private final TrackerDispatchGate gate;
	private final TrackerReplay replay = new TrackerReplay();

	private int epoch;
	private boolean farSync;
	/** Данные staging текущей фазы; после отказа заменяются новыми (зависший рабочий мог остаться со старыми). */
	private TrackerStaging st;
	private boolean abandoned;
	private boolean abandonedCleared;
	/** Пар в прошлом тике (сумма размеров наборов игроков) — для порога «мало работы». */
	private int prevPairs = Integer.MAX_VALUE;
	private Progress progress = Progress.NONE;
	/** Учёт и проверка инвариантов сами упали (не нарушение, а ошибка нашего кода) — больше не зовутся. */
	private boolean checkBroken;

	private final TrackerReplay.Ops replayOps = new TrackerReplay.Ops() {
		@Override
		public void playerPosition(int p) {
			((ServerPlayerEntityExtension) slots.players[p]).vmpTracking$updatePosition();
		}

		@Override
		public void midway() {
			TrackerRuntime.debug().mainFault("проигрывание");
		}

		@Override
		public void remove(int p, Object tracker) {
			ChunkMap.TrackedEntity t = (ChunkMap.TrackedEntity) tracker;
			t.removePlayer(slots.players[p]);
			slots.sets[p].remove(t);
		}

		@Override
		public boolean quarantined(Object tracker) {
			return TrackerRuntime.quarantined((ChunkMap.TrackedEntity) tracker);
		}

		@Override
		public boolean quarantined(int s) {
			return TrackerRuntime.quarantined(slots.slots[s]);
		}

		@Override
		public boolean tickDue(int s) {
			return vis.tickDue(s);
		}

		@Override
		public void tryTick(int s) {
			((EntityTrackerExtension) slots.slots[s]).tryTick();
		}

		@Override
		public void updatePlayer(int s, int p) {
			slots.slots[s].updatePlayer(slots.players[p]);
		}

		@Override
		public void add(int p, int s) {
			slots.sets[p].add(slots.slots[s]);
		}

		@Override
		public void updatePosition(int s) {
			((EntityTrackerExtension) slots.slots[s]).updatePosition();
		}

		@Override
		public void flush(int s) {
			poolTick.flushSlot(s, slots.slots[s]);
		}
	};

	/** Где была фаза, когда наш код на главном потоке бросил исключение. */
	private enum Progress {
		/** Шаг 0 не закончен: могли быть выпущены трекеры staging и частично обновлён {@code areaMap}. */
		NONE,
		/** Шаг 0 закончен; дальше — шаг 1, проигрывание или слияние. */
		STEP0
	}

	TrackerPhase(TrackerHost host, ServerLevel level, ChunkMap chunkMap) {
		this.acc = (TrackerNearbyAccess) host;
		this.level = level;
		this.chunkMap = chunkMap;
		this.times = new TrackerTimings(level.dimension().identifier().getPath());
		this.check = new TrackerCheck(acc, level, chunkMap);
		this.st = new TrackerStaging(level, chunkMap, acc);
		this.vis = new TrackerVisibility(chunkMap, slots);
		this.gate = new TrackerDispatchGate(TrackerRuntime.MIN_PAIRS, TrackerSlots.STEP0_PARALLEL_FROM, TrackerRuntime.poolStep0());
	}

	/** Один тик фазы мира: главный поток. */
	void tick(ChunkMap.DistanceManager dm, Runnable vmp) {
		if (!TrackerRuntime.observed()) {
			vmp.run();
			return;
		}
		farSync = VmpFixes.farSyncOn();
		// исходный путь VMP выпускает из staging сам — учёту призраков VMP перед ним нужен снимок staging
		Runnable original = () -> {
			if (!checkBroken) guardCheck(check::beforeOriginal);
			vmp.run();
		};
		TrackerStats stats = TrackerRuntime.stats();
		// мир без игроков (Энд, пустые измерения): работы там нет — ни счёта, ни замера, ни строк в /threads
		boolean busy = !level.players().isEmpty();
		if (busy) stats.tick();
		boolean doCheck = !checkBroken && check.due(TrackerRuntime.strict());
		if (doCheck) doCheck = guardCheck(check::prepare);
		PhaseTimer timer = ThreadsState.timer();
		long t0 = timer.now();
		times.reset();
		boolean parallel = false;
		try {
			if (TrackerRuntime.parallelAllowed() && !abandoned) {
				if (acc.rozbThreads$playerTrackers().isEmpty()) {
					original.run(); // игроков в мире нет — цикл VMP пустой, остаётся только staging
				} else if (!gate.useParallel(prevPairs,
						acc.rozbThreads$tracker2ChunkPos().size() + acc.rozbThreads$stagingTrackers().size())) {
					stats.small();
					original.run();
				} else {
					parallel = true;
					progress = Progress.NONE;
					try {
						parallelTick(dm);
					} catch (Throwable e) {
						ownError(e, dm, original);
					}
				}
			} else if (TrackerRuntime.anyQuarantined()) {
				acc.rozbThreads$ticketManager(dm);
				VmpSequentialFallback.runTick(acc, st, check, checkBroken, dm, TrackerRuntime::quarantined, farSync);
			} else {
				original.run();
			}
		} finally {
			long all = timer.now() - t0;
			if (busy) times.finish(timer, all, parallel);
			prevPairs = countPairs();
			if (!abandoned) {
				slots.cleanupAfterTick(parallel);
				if (!parallel) st.discardStaged();
			} else if (!abandonedCleared) {
				abandonedCleared = true;
				slots.clearOnAbandon();
				st = new TrackerStaging(level, chunkMap, acc);
			}
			slots.forgetPlayers();
			st.forgetPlayers();
		}
		if (!stats.typesKnown()) guardCheck(this::recordTypes);
		if (!checkBroken) guardCheck(check::afterPhase);
		if (doCheck && !checkBroken) {
			long c0 = timer.now();
			TrackerCheck.Result[] r = new TrackerCheck.Result[1];
			if (guardCheck(() -> r[0] = check.run())) {
				if (busy) times.checked(timer, timer.now() - c0);
				check.report(r[0], TrackerRuntime.strict()); // strict: исключение о нарушениях — намеренно, его печатает VMP
			}
		}
	}

	/**
	 * Учёт и проверка инвариантов — вспомогательное: их собственная ошибка (отражение, неожиданный класс) не должна каждый
	 * тик улетать в {@code catch Throwable} VMP. Один раз в лог со стеком, дальше проверка не идёт.
	 */
	private boolean guardCheck(Runnable r) {
		try {
			r.run();
			return true;
		} catch (RuntimeException | LinkageError e) {
			checkBroken = true;
			RozbThreads.LOG.error("Фаза трекера: ошибка в учёте или проверке инвариантов — проверка выключена до перезапуска", e);
			ThreadsState.violations().record("трекер: ошибка проверки инвариантов");
			return false;
		}
	}

	/** Исключение нашего кода на главном потоке в параллельной фазе: отключение этапа и доделывание тика. */
	private void ownError(Throwable e, ChunkMap.DistanceManager dm, Runnable original) {
		vis.abort();
		abandoned = true;
		Progress at = progress;
		if (TrackerRuntime.stats().state() == TrackerStats.State.FAILED) {
			// этап уже выключен (отказ шага пула в этом же тике) — fail() второй раз не пишет, стек терять нельзя
			RozbThreads.LOG.error("Фаза трекера: ещё одна ошибка на главном потоке, пока тик доделывался после отказа", e);
		}
		TrackerRuntime.fail("ошибка на главном потоке в фазе (" + (at == Progress.NONE ? "шаг 0" : "проигрывание или слияние")
			+ ")", e, Thread.currentThread().getName());
		if (at == Progress.NONE) {
			st = new TrackerStaging(level, chunkMap, acc);
			original.run();
			return;
		}
		Predicate<ChunkMap.TrackedEntity> skip = TrackerRuntime.anyQuarantined() ? TrackerRuntime::quarantined : null;
		// тик трекеров уже прошёл в пуле — их пакеты отправить до повторного sendChanges исходного пути
		if (poolTick.hasPending()) {
			try {
				poolTick.flushPooled(slots, st);
			} catch (Throwable e2) {
				RozbThreads.LOG.error("Фаза трекера: отправка буфера пакетов после отказа тоже упала", e2);
			}
		}
		// ошибка между шагом 0 и барьером шага 1 — секции staging не досчитаны, считает главный поток
		TrackerStaging sg = st.positioned ? st : st.recounted(dm);
		st = new TrackerStaging(level, chunkMap, acc);
		sg.sequential(skip, farSync);
		VmpSequentialFallback.runLoop(acc, dm, skip, true, farSync);
		VmpSequentialFallback.ghostSweep(acc, skip);
	}

	private int countPairs() {
		int n = 0;
		for (ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> s : acc.rozbThreads$playerTrackers().values()) n += s.size();
		return n;
	}

	/** Реальные типы {@code entityMap} и {@code seenBy} (зависят от порядка миксинов Async, VMP, Lithium) — один раз в лог. */
	private void recordTypes() {
		var em = ((TrackerChunkMapAccess) chunkMap).rozbThreads$entityMap();
		String seenBy = "";
		for (ChunkMap.TrackedEntity t : em.values()) {
			seenBy = ((TrackerSlot) t).rozbThreads$seenBy().getClass().getName();
			break;
		}
		if (seenBy.isEmpty()) return;
		String emType = em.getClass().getName();
		TrackerRuntime.stats().types(emType, seenBy);
		ThreadsLog.detail(RozbThreads.LOG, "Фаза трекера: типы полей — ChunkMap.entityMap: {}, TrackedEntity.seenBy: {}, "
			+ "ServerLevel.players: {}", emType, seenBy, level.players().getClass().getName());
	}

	private void parallelTick(ChunkMap.DistanceManager dm) {
		TrackerPool pool = TrackerRuntime.pool();
		// рабочие просыпаются, пока главный выпускает staging и готовит шаг 0 (только при ожидании между шагами)
		pool.prewake();
		// тик трекеров в пуле: только compute и только если сущности polymer узнаются (они остаются главному потоку)
		boolean usePoolTick = TrackerRuntime.poolTick() && TrackerRuntime.mode() == ThreadsConfig.TrackerMode.COMPUTE
			&& TrackerRuntime.polymerOk();
		long timeout = TrackerRuntime.TIMEOUT_MS * 1_000_000L;
		TrackerSlots.StepRunner runner = (kind, name, items, chunk, task, to) -> runStep(pool, kind, name, items, chunk, task, to);
		long z0 = System.nanoTime(), par0 = times.parNanos;
		acc.rozbThreads$ticketManager(dm);
		long s0 = System.nanoTime();
		st.release(check, checkBroken);
		times.stagingNanos += System.nanoTime() - s0;
		AreaMap<ChunkMap.TrackedEntity> areaMap = acc.rozbThreads$areaMap();
		epoch = TrackerRuntime.nextEpoch();
		vis.prepare(areaMap, dm, epoch, farSync);
		boolean step0ok = slots.runStep0(acc, areaMap, epoch, pool, timeout, times, poolTick, runner);
		progress = Progress.STEP0;
		times.step0Nanos += System.nanoTime() - z0 - (times.parNanos - par0);
		if (!step0ok) {
			// позиции и карта VMP уже обновлены: доделать тик исходным путём VMP (staging, цикл по игрокам)
			vis.abort();
			abandoned = true;
			TrackerStaging sg0 = st.positioned ? st : st.recounted(dm);
			st = new TrackerStaging(level, chunkMap, acc);
			sg0.sequential(null, farSync);
			VmpSequentialFallback.runLoop(acc, dm, null, false, farSync);
			return;
		}
		vis.configureStep1(usePoolTick, usePoolTick);
		TrackerRuntime.debug().phase(TrackerRuntime.stats().parallelTicks());
		final TrackerStaging sg = st;
		final int np = slots.playerCount;
		slots.preparePlayerOrder();
		final int[] ord = slots.playerOrder;
		TrackerPool.StepResult r = runStep(pool, PoolSteps.Kind.STEP1, "s1 игроки", np + sg.stagedN, 1,
			i -> {
				if (i < np) {
					vis.computePlayer(ord[i]);
				} else {
					sg.position(i - np, dm);
					sg.compute(i - np, usePoolTick);
				}
			}, timeout);
		if (r.outcome() != TrackerPool.Outcome.DONE) {
			vis.abort();
			abandoned = true;
			if (r.outcome() == TrackerPool.Outcome.TIMEOUT) {
				RozbThreads.LOG.error("Фаза трекера: рабочий поток не дошёл до барьера шага 1 за {} мс, стеки пула:\n{}",
					TrackerRuntime.TIMEOUT_MS, pool.stacks());
				TrackerRuntime.fail("таймаут барьера шага 1 (по игрокам)", null, null);
			} else {
				TrackerRuntime.fail("ошибка в шаге 1 (по игрокам)", r.error(), r.errorThread());
			}
			// шаг 1 ничего общего не менял: доделать тик исходным путём VMP с этого места (staging, цикл по игрокам)
			sg.recounted(dm).sequential(null, farSync);
			st = new TrackerStaging(level, chunkMap, acc);
			VmpSequentialFallback.runLoop(acc, dm, null, false, farSync);
			return;
		}
		sg.positioned = true;
		if (usePoolTick && poolTick.runStep(level, slots, sg, vis, epoch, farSync, pool, timeout, runner)) {
			abandoned = true;
		}
		long y0 = System.nanoTime();
		computeReplay(usePoolTick);
		times.replayNanos += System.nanoTime() - y0;
		times.replayed = true;
	}

	private TrackerPool.StepResult runStep(TrackerPool pool, PoolSteps.Kind kind, String name, int items, int chunk,
			TrackerPool.Task task, long timeout) {
		long t = System.nanoTime();
		TrackerPool.StepResult r = pool.run(name, items, chunk, task, timeout);
		times.parNanos += System.nanoTime() - t;
		times.waitNanos += r.waitNanos();
		times.mainWorkNanos += r.mainNanos();
		if (items > 0) {
			TrackerStats stats = TrackerRuntime.stats();
			stats.step(r.busyThreads());
			stats.poolSteps().record(kind, r.chunks(), items, r.mainChunks(), r.mainNanos(), r.waitNanos(), r.wakeNanos());
		}
		return r;
	}

	/** Режим {@code compute}: staging и списки игроков — на главном потоке в порядке VMP. */
	private void computeReplay(boolean poolTicked) {
		if (poolTicked) {
			poolTick.replayPooled(slots, st, replay, replayOps, times, epoch, farSync);
			return;
		}
		long s0 = System.nanoTime();
		int ticked = st.replay(farSync);
		times.stagingNanos += System.nanoTime() - s0;
		replay.plain(slots.acts, slots.playerCount, slots.seen, epoch, slots.order, replayOps);
		TrackerRuntime.stats().parallel(slots.playerCount, replay.pairs, ticked + replay.ticked, replay.flips, replay.removes,
			st.stagedN);
	}

	public static boolean bufferTracking(Object tracker, Object packet) {
		return TrackerPoolTick.bufferTracking(tracker, packet);
	}

	public static boolean bufferSelf(Object tracker, Object packet) {
		return TrackerPoolTick.bufferSelf(tracker, packet);
	}

	public static boolean bufferFiltered(Object tracker, Object packet, Predicate<ServerPlayer> filter) {
		return TrackerPoolTick.bufferFiltered(tracker, packet, filter);
	}

	ServerLevel level() {
		return level;
	}

	/** Проверка по команде: без сведений «кто сдвинулся» (все пары проверяются по формуле). */
	TrackerCheck.Result checkNow() {
		check.forget();
		return check.run();
	}
}
