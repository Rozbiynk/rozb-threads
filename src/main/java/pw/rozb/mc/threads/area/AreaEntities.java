package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityTickList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsProps;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.TickStats;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import static pw.rozb.mc.threads.area.EntityClassRules.RULES;

/**
 * Тик сущностей по областям (этап 2.2). Заменяет обход
 * списка тика в {@code ServerLevel.tick}: главный поток раскладывает сущности по областям их чанка
 * ({@link AreaEntityClassifier}, {@link AreaEntityBuckets}), пул тикает области под замком 3×3, после барьера главный
 * поток тикает сущности главного потока. Работа одной сущности — ванильная: тот же обработчик, что получал
 * {@code EntityTickList.forEach} (проверка исчезновения, транспорт, {@code tick}).
 *
 * <p>Сколько сущностей и времени главного потока приходится на каждую причину, считает {@link MainReasons} — вторая
 * строка отчёта. Замер — {@code System.nanoTime} после тика каждой сущности главного потока (около 25 нс на
 * сущность); выключается свойством {@code -Drozb.threads.area.mainReasons=false}.
 */
public final class AreaEntities {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int REPORT_PERIOD = 1200;
	private static final long TIMEOUT_NANOS = ThreadsProps.longVal(ThreadsProps.AREA_TIMEOUT_MS, 20000L) * 1_000_000L;
	/** Разбивка сущностей главного потока по причинам: замер времени каждой (вторая строка отчёта). */
	private static final boolean REASONS_ON = ThreadsProps.flagDefaultTrue(ThreadsProps.AREA_MAIN_REASONS);
	/** Сколько самых дорогих причин идёт в строку отчёта поимённо. */
	private static final int REASONS_TOP = 24;
	/** Пишет и читает только главный поток. */
	private static final MainReasons REASONS = new MainReasons();
	private static int lastServerTick = Integer.MIN_VALUE;
	private static long periodServerTicks, profileServerTicks, sampledServerTicks;
	private static boolean samplingThisTick;
	private static final AreaEntityProfile AREA_PROFILE = new AreaEntityProfile();
	private static final MainReasons PROFILE_MAIN = new MainReasons();
	private static final AreaEntityProfile.DebugAccumulator DEBUG_PROFILE = new AreaEntityProfile.DebugAccumulator();

	private static boolean dead;
	/** Сколько дальних взрывов и соседских обновлений у края замка уже попало в журнал; пишет только главный поток. */
	private static long reportedFarExplosions, reportedChains;
	private static long ticks, entitiesSum, mainSum, deferredSum, barrierSum, mainNanos;
	private static final AreaWorkStats WORK = new AreaWorkStats();

	/**
	 * Порядок раздачи областей по времени прошлого тика (ключ {@code "areaOrderByTime": true}, поле
	 * {@link pw.rozb.mc.threads.ThreadsConfig#areaOrderByTime}, или свойство JVM
	 * {@code -Drozb.threads.area.areaOrderByTime=true}; по умолчанию выключено — порядок по числу сущностей и весу спавна).
	 * Вес учитывает соседние области, см. {@link AreaOrder#byTime}.
	 */
	static final boolean ORDER_BY_TIME = AreaChunks.configKey(pw.rozb.mc.threads.ThreadsConfig::areaOrderByTime)
		|| ThreadsProps.flag(ThreadsProps.AREA_ORDER_BY_TIME);
	/** Времена областей прошлой фазы для {@link #ORDER_BY_TIME}, свои у каждого мира. Главный поток. */
	private static final AreaOrder.ByLevel ORDER = new AreaOrder.ByLevel();
	// Фаза копирует порядок в pending. При неизменном числе областей буфер годится и для следующего мира.
	private static long[] areaIds = new long[0];
	private static boolean orderLogged;
	private static final long[] NO_AREAS = new long[0];

	private AreaEntities() {
	}

	/** Сохраняем неизменный признак класса. Скорость и координаты работник проверяет заново. */
	static final class Bucket extends ArrayList<Entity> {
		private final java.util.BitSet borders = new java.util.BitSet();
		boolean hasTnt;

		boolean border(int index) {
			return borders.get(index);
		}

		void append(Entity entity, boolean border) {
			if (border) borders.set(size());
			add(entity);
		}

		@Override
		public void clear() {
			borders.clear();
			hasTnt = false;
			super.clear();
		}
	}

	public static void configure(List<String> mainThreadEntities) {
		AreaEntityClassifier.configure(mainThreadEntities, REASONS);
	}

	/** Влезает ли вся область чтения {@code VexRandomMoveGoal} ({@code bound ± 7} блоков) в замок 3×3 области сущности. */
	static boolean vexBoundInsideLock(int entityCx, int entityCz, int boundX, int boundZ, int areaSize) {
		return AreaEntityClassifier.vexBoundInsideLock(entityCx, entityCz, boundX, boundZ, areaSize);
	}

	/** Освободить буферы раскладки при остановке сервера (явный lifecycle). */
	static void reset() {
		AreaEntityBuckets.releaseBuckets(false);
		dead = false;
		lastServerTick = Integer.MIN_VALUE;
		periodServerTicks = profileServerTicks = sampledServerTicks = 0;
		samplingThisTick = false;
		AREA_PROFILE.reset();
		PROFILE_MAIN.reset();
		DEBUG_PROFILE.reset();
		REASONS.reset();
		ticks = entitiesSum = mainSum = deferredSum = barrierSum = mainNanos = 0;
		WORK.reset();
	}

	/** Выключен ли этап до перезапуска (фаза сломалась). */
	public static boolean dead() {
		return dead;
	}

	/** Обход списка тика сущностей мира. {@code original} — ванильный обход (с тем, что в нём стоит от других модов). */
	public static void tick(ServerLevel level, EntityTickList list, Consumer<Entity> consumer, Consumer<Consumer<Entity>> original) {
		if (dead) {
			original.accept(consumer);
			return;
		}
		int curTick = level.getServer().getTickCount();
		if (curTick != lastServerTick) {
			lastServerTick = curTick;
			periodServerTicks++;
			samplingThisTick = REASONS_ON && (curTick & (AreaEntityProfile.SAMPLE_STRIDE - 1)) == 0;
			if (samplingThisTick) sampledServerTicks++;
			if (DebugReporter.on() && !DEBUG_PROFILE.hasStart()) DEBUG_PROFILE.markStartIfUnset(DebugReporter.clockMillis());
		}
		int size = AreaRuntime.areaSize();
		Long2ObjectLinkedOpenHashMap<Bucket> byArea = AreaEntityBuckets.byArea();
		ConcurrentLinkedQueue<Entity> deferred = AreaEntityBuckets.deferred();
		boolean timedOut = false;
		try {
			double speedLimit = AreaSpeed.limit(size);
			AreaSerial.Mode mode = AreaSerial.poll();
			// strict: счёт тиков каждой сущности для проверки инвариантов в конце (AreaInvariants); в soft — исходный обработчик
			AreaCheck.Ticks<Entity> counted = AreaInvariants.on() ? new AreaCheck.Ticks<>() : null;
			Consumer<Entity> tick = counted == null ? consumer : counted.wrap(consumer);
			if (mode == AreaSerial.Mode.MAIN_FIFO) {
				mainFifo(level, list, tick, original, speedLimit, size, counted);
				return;
			}
			int count = AreaEntityBuckets.layoutDirect(list, speedLimit, size, REASONS_ON, REASONS);
			int moved = AreaEntityBuckets.promoteTnt();
			boolean promoted = moved != 0;
			if (promoted) {
				AreaEntityBuckets.mergeMain(list, size, moved, REASONS_ON, REASONS);
				count -= moved;
			}
			ArrayList<Entity> main = AreaEntityBuckets.main(promoted);
			ArrayList<MainReasons.Slot> why = AreaEntityBuckets.why(promoted);
			AreaPhase.Result r = null;
			boolean debug = DebugReporter.on();
			String dim = debug ? level.dimension().identifier().toString() : null;
			if (!byArea.isEmpty()) {
				AreaPhase phase = AreaRuntime.phase();
				long[] areas;
				if (areaIds.length != byArea.size()) areaIds = new long[byArea.size()];
				byArea.keySet().toArray(areaIds);
				if (ORDER_BY_TIME) {
					if (!orderLogged) {
						orderLogged = true;
						ThreadsLog.detail(LOG, "Порядок раздачи областей фазы сущностей — по времени прошлого тика (areaOrderByTime)");
					}
					// времена прошлой фазы читаются до record: та очищает карту мира под эту фазу
					areas = ORDER.order(level, areaIds, a -> {
						List<Entity> l = byArea.get(a);
						return l == null ? 0 : l.size();
					});
					phase.recordOrder(ORDER.record(level));
				} else {
					areas = AreaOrder.heavyFirst(areaIds, a -> byArea.get(a).size());
				}
				phase.serial(mode == AreaSerial.Mode.SERIAL_WORKER);
				if (debug) DebugReporter.phaseDim(dim);
				final boolean sample = samplingThisTick && REASONS_ON;
				try {
					r = phase.run(areas, a -> {
						Bucket mine = byArea.get(a);
						// тип тикаемой сущности — для отладочной отправки нарушения замка и сэмплинга профиля
						AreaPhase.Worker self = (debug || sample) ? AreaPhase.currentWorker() : null;
						AreaEntityProfile.WorkerAcc acc = sample && self != null ? self.entityAcc() : null;
						for (int i = 0; i < mine.size();) {
							Entity e = mine.get(i);
							EntityType<?> et = (debug || sample) ? e.getType() : null;
							if (self != null && debug) self.ticking = et;
							ChunkPos p = e.chunkPosition();
							// к своей очереди сущность могли увести за замок или разогнать (взрыв соседа толкнул динамит к
							// границе в этом же тике). В области с TNT не даём остатку списка обогнать отложенную сущность.
							if (!AreaGrid.owns(a, p.x(), p.z(), size)
									|| AreaEntityClassifier.pushedOut(e, mine.border(i), speedLimit, size)) {
								i = AreaTntOrder.deferFrom(mine, i, mine.hasTnt, deferred);
								continue;
							}
							long t0 = acc != null ? System.nanoTime() : 0L;
							tick.accept(e);
							if (acc != null) acc.record(BuiltInRegistries.ENTITY_TYPE.getId(et), System.nanoTime() - t0);
							AreaMovedEntities.ticked(e);
							i++;
							// встряска (стенд): пауза между сущностями области
							if (AreaShake.GLOBAL != null) AreaShake.GLOBAL.pause();
						}
					}, AreaRuntime::pump, TIMEOUT_NANOS);
				} finally {
					// после снятия карты под монитором фазы зависший поток в неё уже не пишет
					if (ORDER_BY_TIME) phase.recordOrder(null);
				}
				if (debug) {
					DebugReporter.phase(TickStats.Phase.ENTITIES, r.nanos());
					DebugReporter.hot(dim, r.maxArea(), r.maxAreaNanos());
				}
				if (!r.workersStopped()) timedOut = true;
				barrierSum += barrier(r, "тик сущностей по областям");
				if (r.outcome() != AreaPhase.Outcome.DONE) failed("тик сущностей по областям", r);
			} else {
				// пустая фаза мира: прошлых времён у него нет
				if (ORDER_BY_TIME) ORDER.idle(level);
			}
			long t = System.nanoTime();
			int def = 0;
			long last = t;
			for (int i = 0; i < main.size(); i++) {
				Entity e = main.get(i);
				tick.accept(e);
				AreaMovedEntities.ticked(e);
				if (REASONS_ON) {
					long now = System.nanoTime();
					why.get(i).add(now - last);
					last = now;
				}
			}
			for (Entity e; (e = deferred.poll()) != null; def++) {
				tickDeferred(e, tick, speedLimit, size);
				if (REASONS_ON) {
					long now = System.nanoTime();
					REASONS.slot(MainReasons.Kind.DEFERRED, RULES.get(e.getClass()).name).add(now - last);
					last = now;
				}
			}
			recordMain(System.nanoTime() - t, main.size(), r);
			entitiesSum += count;
			deferredSum += def;
			// strict: инварианты на барьере — после сущностей главного потока, вне замеров фазы и главного потока
			if (counted != null && (r != null || promoted)) AreaInvariants.afterEntities(level, counted,
				AreaInvariants.parts(byArea.values(), main), r == null ? NO_AREAS : byArea.keySet().toLongArray());
			finish(level);
		} finally {
			AreaEntityBuckets.releaseBuckets(!timedOut);
		}
	}

	/** Снимки переноса обновляем и при включённом счётчике, чтобы после его выключения не сравнивать с давним местом. */
	private static void mainFifo(ServerLevel level, EntityTickList list, Consumer<Entity> tick, Consumer<Consumer<Entity>> original,
			double speedLimit, int size, AreaCheck.Ticks<Entity> counted) {
		if (ORDER_BY_TIME) ORDER.idle(level);
		ArrayList<Entity> mainBuf = AreaEntityBuckets.mainBuf();
		list.forEach(e -> {
			AreaMovedEntities.check(e, speedLimit, size);
			if (counted != null) mainBuf.add(e);
		});
		int[] count = {0};
		long t = System.nanoTime();
		original.accept(e -> {
			count[0]++;
			tick.accept(e);
			// Как в обеих частях обычной фазы, завершаем снимок после каждого вызова, включая снятую сущность.
			AreaMovedEntities.ticked(e);
		});
		recordMain(System.nanoTime() - t, count[0], null);
		if (counted != null && !mainBuf.isEmpty()) AreaInvariants.afterEntities(level, counted, List.of(mainBuf), NO_AREAS);
		finish(level);
	}

	private static void recordMain(long mainTook, int count, AreaPhase.Result r) {
		mainNanos += mainTook;
		mainSum += count;
		ticks++;
		if (r != null) WORK.record(r);
		if (DebugReporter.on()) {
			DebugReporter.phase(TickStats.Phase.MAIN, mainTook);
			DebugReporter.areas(r == null ? 0 : r.areas());
		}
	}

	private static void finish(ServerLevel level) {
		if (level.getPathTypeCache() instanceof AreaPathTypes types) types.tick();
		if (ticks >= REPORT_PERIOD) report();
	}

	/**
	 * Тик сущности, которую к её очереди увели за замок: главный поток после барьера. Увести могла и команда из точки
	 * безопасности посреди фазы — тогда снимок старого места заводится здесь, раскладка переноса ещё не видела.
	 */
	private static void tickDeferred(Entity e, Consumer<Entity> consumer, double speedLimit, int size) {
		AreaMovedEntities.check(e, speedLimit, size);
		consumer.accept(e);
		AreaMovedEntities.ticked(e);
	}

	/**
	 * Барьер после фазы — и при сбое: иначе отложенное потоками областей не попадёт в сохранение. При ошибке в фазе
	 * все потоки уже стоят. После таймаута зависший поток ещё может писать мир: применяется только то, что мир не пишет
	 * ({@link AreaBarrier#applyAfterTimeout}), отброшенное — числом в журнал. Главный поток; возвращает число применённых.
	 */
	static int barrier(AreaPhase.Result r, String what) {
		if (r.workersStopped()) return AreaBarrier.apply();
		AreaBarrier.Partial p = AreaBarrier.applyAfterTimeout();
		if (p.dropped() > 0) {
			LOG.error("rozb-threads, {}: таймаут фазы — отброшено записей барьера, которые пишут мир (блоки, взрывы, далёкие "
				+ "POI): {}; применено без мира: {}", what, p.dropped(), p.applied());
		}
		return p.applied();
	}

	/**
	 * Фаза областей не закончилась (исключение в работе области или таймаут): области могли не дотикать своё, а зависший
	 * поток — остаться в мире, продолжать тик нельзя. Этап выключается, сервер останавливается с отчётом и сохранением.
	 */
	static void failed(String what, AreaPhase.Result r) {
		dead = true;
		String why = r.outcome() == AreaPhase.Outcome.TIMEOUT ? "таймаут фазы" : "ошибка в фазе: " + r.error();
		ThreadsState.violations().recordLocal(what + ": " + why);
		// отладочная отправка: событие и сразу пачка сбоя — до остановки сервера
		if (r.outcome() == AreaPhase.Outcome.TIMEOUT) {
			DebugReporter.failure("timeout", what + ": таймаут фазы областей, сервер останавливается", null, r.report(), null);
		} else {
			DebugReporter.failure("poolException", what + ": исключение в потоке области, сервер останавливается", r.error(), null, null);
		}
		LOG.error("rozb-threads, {}: {}.{}", what, why, r.report() == null ? "" : "\n" + r.report(), r.error());
		Throwable cause = r.error() != null ? r.error() : new IllegalStateException("rozb-threads: поток области не "
			+ "закончил работу за " + TIMEOUT_NANOS / 1_000_000 + " мс");
		CrashReport report = CrashReport.forThrowable(cause, "rozb-threads: " + what);
		if (r.report() != null) report.addCategory("rozb-threads: потоки областей").setDetail("Стеки", r.report());
		throw new ReportedException(report);
	}

	static long timeoutNanos() {
		return TIMEOUT_NANOS;
	}

	/** Поток области попросил чанк, которого нет. */
	public static Object load(ServerChunkCache cache, int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status) {
		return AreaRuntime.loadChunk(cache, x, z, status);
	}

	private static void report() {
		String line = org.slf4j.helpers.MessageFormatter.arrayFormat("Тик сущностей по областям за {} тиков миров: сущностей в областях на тик {}, на главном {}, отложено {}, записей барьера {}; "
				+ "областей {}, одновременно до {}; фаза {} мс в среднем, худшая {} мс; главный поток {} мс в среднем; точек "
				+ "безопасности {}; в тиках с областями ({}): фаза {} мс, работа потоков {} мс, самая долгая область {} мс",
			new Object[] {ticks, avg(entitiesSum), avg(mainSum), avg(deferredSum), avg(barrierSum), avg(WORK.areas), avg(WORK.parallel),
			String.format("%.2f", WORK.nanos / 1e6 / ticks), String.format("%.2f", WORK.peakNanos / 1e6),
			String.format("%.2f", mainNanos / 1e6 / ticks), WORK.safepoints, WORK.runs, WORK.perRun(WORK.nanos), WORK.perRun(WORK.workerNanos), WORK.perRun(WORK.longestNanos)}).getMessage();
		ThreadsLog.detail(LOG, line);
		AreaGate.entitiesLine(line);
		// разбивка главного потока по причинам — отдельной строкой: поля первой читают панель и скрипты
		String reasons = REASONS.line(ticks, REASONS_TOP);
		if (reasons != null) ThreadsLog.detail(LOG, reasons);
		AreaGate.mainReasonsLine(reasons);
		// кэш чанков потоков (опытный ключ areaChunkCache) — тоже отдельной строкой, за обе фазы областей
		String cache = AreaRuntime.chunkCacheLine();
		if (cache != null) ThreadsLog.detail(LOG, cache);
		// strict: счёт проверок инвариантов и встряска — тоже отдельными строками (стенд)
		String inv = AreaCheck.line();
		if (inv != null) ThreadsLog.detail(LOG, inv);
		String shake = AreaRuntime.shakeLine();
		if (shake != null) ThreadsLog.detail(LOG, "Фаза областей, отладка стенда: {}", shake);
		long far = AreaExplosions.deferredCount(), chains = AreaNeighborChains.deferredCount();
		if (far != reportedFarExplosions || chains != reportedChains) {
			ThreadsLog.detail(LOG, "У края замка 3×3 исполнено на барьере с запуска: взрывов {}, соседских обновлений {}", far, chains);
			reportedFarExplosions = far;
			reportedChains = chains;
		}
		if (DebugReporter.on()) debugFallbacks();
		PROFILE_MAIN.mergeFrom(REASONS);
		profileServerTicks += periodServerTicks;
		periodServerTicks = 0;
		AreaPhase existing = AreaRuntime.existing();
		if (existing != null) existing.drainEntityProfile(AREA_PROFILE);
		java.util.function.IntFunction<String> typeName = id -> {
			EntityType<?> et = BuiltInRegistries.ENTITY_TYPE.byId(id);
			return et == null ? "#" + id : AreaEntityProfile.shortName(String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(et)));
		};
		if (profileServerTicks >= AreaEntityProfile.PROFILE_PERIOD_TICKS) {
			String areaLine = AREA_PROFILE.reportLine(sampledServerTicks, profileServerTicks, typeName, AreaEntityProfile.REPORT_TOP);
			if (areaLine != null) ThreadsLog.detail(LOG, areaLine);
			AreaGate.entityProfileLine(areaLine);
			if (DebugReporter.on()) {
				DEBUG_PROFILE.accumulateAndMaybeEmit(AREA_PROFILE, PROFILE_MAIN, sampledServerTicks, profileServerTicks,
					DebugReporter.clockMillis(), DebugReporter.periodMillis(), typeName,
					pw.rozb.mc.threads.debugreport.DebugText.MAX_MSG, DebugReporter::entityProfile);
			}
			AREA_PROFILE.reset();
			PROFILE_MAIN.reset();
			profileServerTicks = 0;
			sampledServerTicks = 0;
		} else if (AreaGate.entityProfileLine() == null && sampledServerTicks > 0) {
			AreaGate.entityProfileLine(AREA_PROFILE.reportLine(sampledServerTicks, profileServerTicks, typeName,
				AreaEntityProfile.REPORT_TOP));
		}
		REASONS.reset();
		ticks = entitiesSum = mainSum = deferredSum = barrierSum = mainNanos = 0;
		WORK.reset();
	}

	/** Виды отказа на главный поток, которые идут в отладочную отправку: сущность могла бы тикать в области. */
	private static final java.util.EnumSet<MainReasons.Kind> FALLBACKS = java.util.EnumSet.of(MainReasons.Kind.MOVED,
		MainReasons.Kind.DEFERRED, MainReasons.Kind.FAST, MainReasons.Kind.PORTAL);
	/** Порог шума для отладочной отправки: вид отказа дешевле 0,2 мс/тик не забивает ленту событий. */
	static final long DEBUG_FALLBACK_MIN_NANOS_PER_TICK = 200_000L;

	/**
	 * Отказы на главный поток за отчётный период — по событию на вид, стоящий не меньше
	 * {@link #DEBUG_FALLBACK_MIN_NANOS_PER_TICK}: средние мс/тик, сколько сущность-тиков и до трёх самых дорогих
	 * причин (классы сущностей). Главный поток, перед {@code REASONS.reset()}.
	 */
	private static void debugFallbacks() {
		collectDebugFallbacks(REASONS, ticks, DebugReporter::mainFallback);
	}

	static void collectDebugFallbacks(MainReasons reasons, long periodTicks, java.util.function.BiConsumer<String, Long> sink) {
		java.util.Map<MainReasons.Kind, long[]> byKind = new java.util.EnumMap<>(MainReasons.Kind.class);
		java.util.Map<MainReasons.Kind, List<String>> top = new java.util.EnumMap<>(MainReasons.Kind.class);
		for (MainReasons.Slot s : reasons.sorted()) {
			if (!FALLBACKS.contains(s.kind)) continue;
			byKind.computeIfAbsent(s.kind, k -> new long[2])[0] += s.count();
			byKind.get(s.kind)[1] += s.nanos();
			List<String> l = top.computeIfAbsent(s.kind, k -> new ArrayList<>());
			if (l.size() < 3) l.add(s.label());
		}
		long denom = Math.max(1L, periodTicks);
		for (var e : byKind.entrySet()) {
			long nanosPerTick = e.getValue()[1] / denom;
			if (nanosPerTick < DEBUG_FALLBACK_MIN_NANOS_PER_TICK) continue;
			String ms = String.format(java.util.Locale.ROOT, "%.1f мс/тик", nanosPerTick / 1e6);
			sink.accept(e.getKey().title + " (" + ms + "): " + String.join("; ", top.get(e.getKey())), e.getValue()[0]);
		}
	}

	private static String avg(long sum) {
		return String.format("%.1f", (double) sum / Math.max(1, ticks));
	}
}
