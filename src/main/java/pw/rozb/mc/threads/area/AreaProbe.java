package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.CrashReport;
import net.minecraft.ReportedException;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsState;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Проба фазы областей (этап 2.1, включается {@link AreaGate}): каркас {@link AreaPhase} на настоящем мире до того, как в
 * области уйдёт настоящая работа. В конце тика мира главный поток раскладывает тикающие чанки по областям и ждёт
 * барьера; работа области читает свои чанки и их соседей через {@code ServerChunkCache.getChunk} (путь потока области —
 * {@code AreaChunkCacheMixin}) и, по свойству, просит незагруженный чанк — точка безопасности с настоящей ванильной
 * загрузкой на главном потоке. В мир проба не пишет. Сбой или таймаут фазы — запись в нарушения, проба выключается до
 * перезапуска. Со свойством {@code onTimeout=crash} таймаут роняет сервер штатно, с сохранением мира — так работает
 * сторож этапа 2.2, когда области начнут менять мир.
 */
public final class AreaProbe {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int REPORT_PERIOD = 1200;

	/** Запрос точки безопасности: чанк, который должен загрузить главный поток. */
	public record ChunkRequest(ServerChunkCache cache, int x, int z, ChunkStatus status) {
	}

	private static boolean dead;

	// счётчики с прошлой строки отчёта; пишет главный поток, кроме атомарных
	private static long ticks, areasSum, parallelSum, safepoints, requests, pumpNanos, stallNanos, phaseNanos, maxPhaseNanos;
	private static final AtomicLong CHUNKS_READ = new AtomicLong();
	private static final AtomicLong MISSING = new AtomicLong();
	private static final AtomicLong BE_READ = new AtomicLong();
	private static final AtomicLong ASKED = new AtomicLong();
	private static final AtomicLong WORKS = new AtomicLong();

	private AreaProbe() {
	}

	public static void register(int size, int threads) {
		AreaRuntime.configure(size, threads);
		LOG.warn("ПРОБА ФАЗЫ ОБЛАСТЕЙ включена (-D{}): область {} чанков, пул {}, точка безопасности каждые {} работ{}; не для "
			+ "живого сервера", AreaGate.PROBE, size, threads, AreaGate.safepointEvery(), AreaGate.holdLock() ? " под общим замком" : "");
		ServerTickEvents.END_LEVEL_TICK.register(AreaProbe::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> AreaRuntime.close());
	}

	/** Поток области попросил чанк, которого нет: точка безопасности. Зовётся из миксина в потоке области. */
	public static ChunkAccess load(ServerChunkCache cache, int x, int z, ChunkStatus status) {
		AreaPhase p = AreaRuntime.existing();
		if (p == null) return null;
		return (ChunkAccess) p.safepoint(new ChunkRequest(cache, x, z, status));
	}

	/** Чтение или запрос чанка вне замка 3×3 потока — нарушение (проверка потока этапа 2). */
	public static void foreign(AreaPhase.Worker w, int x, int z) {
		ThreadsState.violations().record("проба областей: поток области " + AreaGrid.text(w.area()) + " обратился к чанку "
			+ x + "," + z + " вне своего замка 3×3");
	}

	private static void tick(ServerLevel level) {
		if (dead) return;
		AreaPhase p = AreaRuntime.phase();
		int size = AreaRuntime.areaSize();
		Long2ObjectLinkedOpenHashMap<LongArrayList> byArea = new Long2ObjectLinkedOpenHashMap<>();
		level.getChunkSource().chunkMap.forEachBlockTickingChunk(c -> {
			ChunkPos pos = c.getPos();
			byArea.computeIfAbsent(AreaGrid.ofChunk(pos.x(), pos.z(), size), k -> new LongArrayList()).add(pos.pack());
		});
		if (byArea.isEmpty()) return;
		long[] areas = byArea.keySet().toLongArray();
		ServerChunkCache cache = level.getChunkSource();
		int every = AreaGate.safepointEvery();
		boolean hold = AreaGate.holdLock();
		AreaPhase ph = p;
		AreaPhase.Result r = p.run(areas, a -> work(ph, level, cache, a, byArea.get(a), size, every, hold), AreaProbe::pump,
			AreaGate.timeoutNanos());
		ticks++;
		areasSum += r.areas();
		parallelSum += r.maxParallel();
		safepoints += r.safepoints();
		requests += r.requests();
		pumpNanos += r.pumpNanos();
		stallNanos += r.stallNanos();
		phaseNanos += r.nanos();
		maxPhaseNanos = Math.max(maxPhaseNanos, r.nanos());
		if (r.outcome() != AreaPhase.Outcome.DONE) {
			dead = true;
			String why = r.outcome() == AreaPhase.Outcome.TIMEOUT ? "таймаут фазы" : "ошибка в фазе: " + r.error();
			ThreadsState.violations().record("проба областей: " + why);
			LOG.error("Проба фазы областей: {} — проба выключена до перезапуска.{}", why,
				r.report() == null ? "" : "\n" + r.report(), r.error());
			if (r.outcome() == AreaPhase.Outcome.TIMEOUT && AreaGate.crashOnTimeout()) {
				// Сторож этапа 2.2: поток области завис, дальше тикать мир нельзя. Исключение из тика мира сервер
				// обрабатывает сам — отчёт о падении и штатная остановка с сохранением; ванильный сторож (max-tick-time)
				// убил бы процесс без сохранения, поэтому срок фазы должен быть заметно меньше его срока.
				CrashReport report = CrashReport.forThrowable(new IllegalStateException("rozb-threads: поток области не закончил "
					+ "работу за " + AreaGate.timeoutNanos() / 1_000_000 + " мс"), "rozb-threads: зависла фаза областей");
				report.addCategory("rozb-threads: потоки областей").setDetail("Стеки", r.report());
				throw new ReportedException(report);
			}
			return;
		}
		if (ticks >= REPORT_PERIOD) report();
	}

	private static void work(AreaPhase p, ServerLevel level, ServerChunkCache cache, long area, LongArrayList chunks, int size, int every,
			boolean hold) {
		long n = WORKS.incrementAndGet();
		if (n == AreaGate.hangAfter()) {
			LOG.warn("Проба фазы областей: работа области {} зависает по свойству hangAfter (тест сторожа)", AreaGrid.text(area));
			while (true) {
				try {
					Thread.sleep(1000);
				} catch (InterruptedException ignored) {
					// тест: висим до конца процесса
				}
			}
		}
		int read = 0, missing = 0, nulls = 0, beRead = 0;
		for (int i = 0; i < chunks.size(); i++) {
			long pos = chunks.getLong(i);
			int x = ChunkPos.getX(pos), z = ChunkPos.getZ(pos);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					ChunkAccess c = cache.getChunk(x + dx, z + dz, ChunkStatus.FULL, false);
					if (c == null) {
						if (dx == 0 && dz == 0) missing++;
						continue;
					}
					read++;
					if (!(c instanceof LevelChunk lc)) continue;
					// проверки потока: getChunkNow и getBlockEntity вне главного потока в ваниле молча отдают null
					if (cache.getChunkNow(x + dx, z + dz) != lc) nulls++;
					if (dx != 0 || dz != 0) continue;
					int k = 0;
					for (BlockPos be : lc.getBlockEntities().keySet()) {
						if (level.getBlockEntity(be) == null) nulls++;
						if (++k >= 4) break;
					}
					beRead += k;
				}
			}
		}
		CHUNKS_READ.addAndGet(read);
		BE_READ.addAndGet(beRead);
		if (nulls > 0) {
			ThreadsState.violations().record("проба областей: getChunkNow или getBlockEntity отдали поток области null — проверка "
				+ "потока не снята, область " + AreaGrid.text(area), nulls);
		}
		if (missing > 0) MISSING.addAndGet(missing);
		if (every <= 0 || n % every != 0) return;
		// незагруженный чанк внутри своего замка 3×3: идём от области наружу по её окрестности
		int ax = AreaGrid.x(area), az = AreaGrid.z(area);
		for (int cx = (ax - 1) * size; cx < (ax + 2) * size; cx++) {
			for (int cz = (az - 1) * size; cz < (az + 2) * size; cz++) {
				if (cache.getChunk(cx, cz, ChunkStatus.FULL, false) != null) continue;
				ASKED.incrementAndGet();
				if (hold) p.lockHandlers();
				try {
					if (cache.getChunk(cx, cz, ChunkStatus.FULL, true) == null) {
						ThreadsState.violations().record("проба областей: точка безопасности не загрузила чанк " + cx + "," + cz);
					}
				} finally {
					if (hold) p.unlockHandlers();
				}
				return;
			}
		}
	}

	private static void pump(List<AreaPhase.Request> reqs) {
		AreaRuntime.pump(reqs);
	}

	private static void report() {
		LOG.info("Проба фазы областей за {} тиков миров: областей на тик {}, одновременно до {} (в среднем), фаза {} мс в "
				+ "среднем, худшая {} мс; точек безопасности {}, запросов {} (просили {}), прокачка {} мс всего, простой потоков {} мс; "
				+ "чанков прочитано {}, блок-сущностей {}, тикающих не нашли {}",
			ticks, fmt(areasSum, ticks), fmt(parallelSum, ticks), ms(phaseNanos / Math.max(1, ticks)), ms(maxPhaseNanos),
			safepoints, requests, ASKED.getAndSet(0), ms(pumpNanos), ms(stallNanos), CHUNKS_READ.getAndSet(0), BE_READ.getAndSet(0), MISSING.getAndSet(0));
		ticks = areasSum = parallelSum = safepoints = requests = pumpNanos = stallNanos = phaseNanos = maxPhaseNanos = 0;
	}

	private static String fmt(long sum, long n) {
		return String.format("%.1f", (double) sum / Math.max(1, n));
	}

	private static String ms(long nanos) {
		return String.format("%.2f", nanos / 1e6);
	}
}
