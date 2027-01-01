package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaPhaseTest {
	private static final long SECOND = 1_000_000_000L;
	private static final AreaPhase.Pump NO_PUMP = r -> {
		throw new AssertionError("точки безопасности не ждали");
	};
	private AreaPhase phase;

	@AfterEach
	void close() {
		if (phase != null) phase.close();
	}

	private static long[] square(int n) {
		long[] a = new long[n * n];
		for (int x = 0; x < n; x++) for (int z = 0; z < n; z++) a[x * n + z] = AreaGrid.key(x - n / 2, z - n / 2);
		return a;
	}

	@Test
	void gridMath() {
		assertEquals(AreaGrid.key(0, 0), AreaGrid.ofChunk(7, 0, 8));
		assertEquals(AreaGrid.key(-1, -1), AreaGrid.ofChunk(-1, -8, 8));
		assertEquals(AreaGrid.key(-2, 1), AreaGrid.ofChunk(-9, 8, 8));
		long k = AreaGrid.key(-3, 5);
		assertEquals(-3, AreaGrid.x(k));
		assertEquals(5, AreaGrid.z(k));
		assertTrue(AreaGrid.conflict(AreaGrid.key(0, 0), AreaGrid.key(2, -2)));
		assertFalse(AreaGrid.conflict(AreaGrid.key(0, 0), AreaGrid.key(3, 0)));
		assertFalse(AreaGrid.conflict(AreaGrid.key(0, 0), AreaGrid.key(0, -3)));
		assertTrue(AreaGrid.owns(AreaGrid.key(0, 0), -8, 15, 8));
		assertFalse(AreaGrid.owns(AreaGrid.key(0, 0), 16, 0, 8));
		assertFalse(AreaGrid.owns(AreaGrid.key(0, 0), 0, -9, 8));
	}

	@Test
	void everyAreaRunsOnceAndLocksNeverOverlap() {
		phase = new AreaPhase(4, "t-area-");
		Set<Long> now = ConcurrentHashMap.newKeySet();
		AtomicReference<String> clash = new AtomicReference<>();
		for (int round = 0; round < 60; round++) {
			long[] areas = square(3 + round % 6);
			ConcurrentHashMap<Long, AtomicInteger> runs = new ConcurrentHashMap<>();
			AreaPhase.Result r = phase.run(areas, a -> {
				for (long other : now) {
					if (AreaGrid.conflict(a, other)) clash.compareAndSet(null, AreaGrid.text(a) + " и " + AreaGrid.text(other));
				}
				now.add(a);
				assertEquals(a, AreaPhase.currentWorker().area());
				runs.computeIfAbsent(a, x -> new AtomicInteger()).incrementAndGet();
				Thread.onSpinWait();
				now.remove(a);
			}, NO_PUMP, 10 * SECOND);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome());
			assertNull(clash.get(), "одновременно тикали пересекающиеся области");
			assertEquals(areas.length, runs.size());
			for (AtomicInteger n : runs.values()) assertEquals(1, n.get());
		}
		assertFalse(phase.broken());
		assertNull(AreaPhase.currentWorker());
	}

	@Test
	void farAreasRunInParallel() {
		phase = new AreaPhase(4, "t-area-");
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(3, 0), AreaGrid.key(0, 3), AreaGrid.key(3, 3)};
		CountDownLatch all = new CountDownLatch(4);
		AreaPhase.Result r = phase.run(areas, a -> {
			all.countDown();
			assertTrue(all.await(5, TimeUnit.SECONDS), "четыре далёкие области должны идти одновременно");
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome());
		assertEquals(4, r.maxParallel());
	}

	@Test
	void neighboursNeverRunTogether() {
		phase = new AreaPhase(4, "t-area-");
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(1, 0), AreaGrid.key(2, 2), AreaGrid.key(0, 1)};
		AreaPhase.Result r = phase.run(areas, a -> Thread.sleep(5), NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome());
		assertEquals(1, r.maxParallel());
	}

	@Test
	void safepointRunsWhileEveryWorkerIsStopped() {
		phase = new AreaPhase(4, "t-area-");
		AtomicLong spins = new AtomicLong();
		AtomicInteger pumps = new AtomicInteger();
		AtomicReference<String> bad = new AtomicReference<>();
		long[] areas = new long[16];
		for (int i = 0; i < 16; i++) areas[i] = AreaGrid.key(i * 3, 0);
		for (int round = 0; round < 50; round++) {
			AreaPhase.Result r = phase.run(areas, a -> {
				for (int i = 0; i < 2000; i++) spins.incrementAndGet();
				if (AreaGrid.x(a) % 2 == 0) {
					Object got = phase.safepoint("чанк " + AreaGrid.text(a));
					if (!("ответ на чанк " + AreaGrid.text(a)).equals(got)) bad.compareAndSet(null, "не тот ответ: " + got);
				}
				for (int i = 0; i < 2000; i++) spins.incrementAndGet();
			}, reqs -> {
				pumps.incrementAndGet();
				long before = spins.get();
				Thread.sleep(1);
				if (spins.get() != before) bad.compareAndSet(null, "поток области работал во время точки безопасности");
				for (AreaPhase.Request q : reqs) q.result = "ответ на " + q.what;
			}, 10 * SECOND);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome());
			assertEquals(8, r.requests());
			assertTrue(r.safepoints() >= 1 && r.safepoints() <= 8);
		}
		assertNull(bad.get());
		assertTrue(pumps.get() >= 50);
	}

	@Test
	void safepointWhileHoldingHandlersLock() {
		phase = new AreaPhase(3, "t-area-");
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(3, 0), AreaGrid.key(6, 0)};
		AtomicInteger inside = new AtomicInteger();
		AtomicReference<String> bad = new AtomicReference<>();
		CountDownLatch holderIn = new CountDownLatch(1);
		for (int round = 0; round < 30; round++) {
			AreaPhase.Result r = phase.run(areas, a -> {
				if (AreaGrid.x(a) != 0) holderIn.await(5, TimeUnit.SECONDS);
				phase.lockHandlers();
				try {
					phase.lockHandlers(); // реентерабельность
					if (inside.incrementAndGet() != 1) bad.compareAndSet(null, "двое под общим замком");
					holderIn.countDown();
					if (AreaGrid.x(a) == 0) phase.safepoint("под замком");
					inside.decrementAndGet();
					phase.unlockHandlers();
				} finally {
					phase.unlockHandlers();
				}
			}, reqs -> {
				// остальные потоки ждут замок, который держит остановленный: главный поток обязан сюда дойти
				phase.lockHandlers(); // главному потоку в точке безопасности замок выдаётся сразу
				phase.unlockHandlers();
				for (AreaPhase.Request q : reqs) q.result = Boolean.TRUE;
			}, 10 * SECOND);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome(), String.valueOf(r.report()));
			assertEquals(1, r.safepoints());
		}
		assertNull(bad.get());
	}

	@Test
	void handlersLockSerializesWorkersAndOutsiders() throws Exception {
		phase = new AreaPhase(4, "t-area-");
		long[] areas = new long[12];
		for (int i = 0; i < 12; i++) areas[i] = AreaGrid.key(i * 3, 0);
		AtomicInteger inside = new AtomicInteger();
		AtomicReference<String> bad = new AtomicReference<>();
		AtomicInteger outsiderTurns = new AtomicInteger();
		Thread outsider = new Thread(() -> {
			while (!Thread.currentThread().isInterrupted()) {
				phase.lockHandlers();
				if (inside.incrementAndGet() != 1) bad.compareAndSet(null, "чужой поток и рабочий под замком вместе");
				outsiderTurns.incrementAndGet();
				inside.decrementAndGet();
				phase.unlockHandlers();
				Thread.onSpinWait();
			}
		}, "t-outsider");
		outsider.start();
		try {
			for (int round = 0; round < 40; round++) {
				AreaPhase.Result r = phase.run(areas, a -> {
					for (int i = 0; i < 20; i++) {
						phase.lockHandlers();
						if (inside.incrementAndGet() != 1) bad.compareAndSet(null, "двое под общим замком");
						inside.decrementAndGet();
						phase.unlockHandlers();
					}
					if (AreaGrid.x(a) % 4 == 0) phase.safepoint("x");
				}, reqs -> {
					for (AreaPhase.Request q : reqs) q.result = 1;
				}, 10 * SECOND);
				assertEquals(AreaPhase.Outcome.DONE, r.outcome(), String.valueOf(r.report()));
			}
		} finally {
			outsider.interrupt();
			outsider.join(5000);
		}
		assertNull(bad.get());
		assertTrue(outsiderTurns.get() > 0);
	}

	@Test
	void workExceptionStopsHandingOutAndBreaksPhase() {
		phase = new AreaPhase(2, "t-area-");
		long[] areas = new long[40];
		for (int i = 0; i < 40; i++) areas[i] = AreaGrid.key(i * 3, 0);
		AtomicInteger ran = new AtomicInteger();
		CountDownLatch lockedBeforeThrow = new CountDownLatch(1);
		AreaPhase.Result r = phase.run(areas, a -> {
			ran.incrementAndGet();
			if (AreaGrid.x(a) == 0) {
				phase.lockHandlers(); // замок, не отпущенный упавшей работой, не должен повесить остальных
				lockedBeforeThrow.countDown();
				throw new IllegalArgumentException("сломалась область");
			}
			try {
				assertTrue(lockedBeforeThrow.await(5, TimeUnit.SECONDS), "первый поток не захватил замок");
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
			phase.lockHandlers();
			phase.unlockHandlers();
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.FAILED, r.outcome());
		assertEquals("сломалась область", r.error().getMessage());
		assertTrue(ran.get() <= 2, "после ошибки области раздаваться не должны: ran=" + ran.get());
		assertTrue(phase.broken());
		assertThrows(IllegalStateException.class, () -> phase.run(areas, a -> {
		}, NO_PUMP, SECOND));
	}

	@Test
	void pumpExceptionReleasesWaiters() {
		phase = new AreaPhase(3, "t-area-");
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(3, 0), AreaGrid.key(6, 0)};
		AtomicInteger refused = new AtomicInteger();
		AreaPhase.Result r = phase.run(areas, a -> {
			try {
				phase.safepoint("x");
			} catch (IllegalStateException e) {
				refused.incrementAndGet();
				throw e;
			}
		}, reqs -> {
			throw new IllegalStateException("прокачка упала");
		}, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.FAILED, r.outcome());
		assertEquals("прокачка упала", r.error().getMessage());
		assertTrue(phase.broken());
	}

	@Test
	void hangEndsWithTimeoutReportAndBrokenPhase() throws Exception {
		phase = new AreaPhase(2, "t-area-");
		CountDownLatch release = new CountDownLatch(1);
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(3, 0), AreaGrid.key(0, 1)};
		long t = System.nanoTime();
		AreaPhase.Result r = phase.run(areas, a -> {
			if (AreaGrid.x(a) == 0 && AreaGrid.z(a) == 0) release.await();
		}, NO_PUMP, SECOND / 5);
		long took = System.nanoTime() - t;
		assertEquals(AreaPhase.Outcome.TIMEOUT, r.outcome());
		assertTrue(took < 5 * SECOND);
		assertNotNull(r.report());
		assertTrue(r.report().contains("область 0,0"), r.report());
		assertTrue(r.report().contains("AreaPhaseTest"), r.report());
		assertTrue(phase.broken());
		release.countDown();
	}

	@Test
	void longPumpDoesNotCountAsHang() {
		phase = new AreaPhase(2, "t-area-");
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(3, 0)};
		AreaPhase.Result r = phase.run(areas, a -> phase.safepoint("долгая загрузка"), reqs -> {
			Thread.sleep(400);
			for (AreaPhase.Request q : reqs) q.result = 1;
		}, SECOND / 5);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome(), String.valueOf(r.report()));
		assertTrue(r.pumpNanos() >= 400_000_000L);
		assertFalse(phase.broken());
	}

	@Test
	void orderTimeExcludesSafepoint() {
		phase = new AreaPhase(2, "t-area-");
		long slow = AreaGrid.key(0, 0), wait = AreaGrid.key(3, 0);
		it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap order = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
		phase.recordOrder(order);
		AreaPhase.Result r = phase.run(new long[] {slow, wait}, a -> {
			if (a == slow) {
				// работа области с точкой безопасности внутри: работа в порядок идёт, ожидание точки — нет
				phase.safepoint("загрузка при спавне");
				sleep(200);
			} else {
				phase.safepoint("долгая загрузка");
			}
		}, reqs -> {
			Thread.sleep(300);
			for (AreaPhase.Request q : reqs) q.result = 1;
		}, 5 * SECOND);
		phase.recordOrder(null);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome(), String.valueOf(r.report()));
		assertTrue(order.get(slow) >= 200_000_000L, "порядок — с работой: " + order.get(slow));
		assertTrue(order.get(slow) < 400_000_000L, "порядок — без ожидания точки: " + order.get(slow));
		assertTrue(order.get(wait) < 100_000_000L, "только ожидание точки: " + order.get(wait));
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void safepointRequestsStuckBehindHangAreReleasedOnTimeout() throws Exception {
		phase = new AreaPhase(2, "t-area-");
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch refused = new CountDownLatch(1);
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(3, 0)};
		AreaPhase.Result r = phase.run(areas, a -> {
			if (AreaGrid.x(a) == 0) {
				release.await();
				return;
			}
			try {
				phase.safepoint("никогда не обслужат");
			} catch (IllegalStateException e) {
				refused.countDown();
			}
		}, NO_PUMP, SECOND / 5);
		assertEquals(AreaPhase.Outcome.TIMEOUT, r.outcome());
		assertTrue(refused.await(5, TimeUnit.SECONDS), "ждущий точку безопасности должен выйти после таймаута");
		release.countDown();
	}

	@Test
	void randomMixSoak() {
		phase = new AreaPhase(4, "t-area-");
		mixSoak(400);
	}

	/**
	 * Та же смесь со встряской и пулом больше числа ядер: паузы у взятия и отдачи области, у общего замка и точки
	 * безопасности меняют расписание, а гарантии те же — замки 3×3 не пересекаются, под общим замком один, во время точки
	 * безопасности никто не работает, каждая фаза доходит до барьера.
	 */
	@Test
	void randomMixSoakWithShake() {
		AreaShake shake = new AreaShake(100);
		int threads = Math.max(8, Runtime.getRuntime().availableProcessors() + 2);
		phase = new AreaPhase(threads, "t-shake-", new HandlersLock(), shake);
		mixSoak(150);
		assertTrue(shake.pauses() > 0, "встряска ни разу не постояла");
		// пауз — у взятия и отдачи каждой области, у замка и точки безопасности: заметно больше одной на область
		assertTrue(shake.calls() > 300, "точек встряски " + shake.calls());
	}

	@Test
	void shakeIsOnlyForAreaWorkers() throws Exception {
		AreaShake shake = new AreaShake(100);
		HandlersLock lock = new HandlersLock();
		phase = new AreaPhase(2, "t-shake-own-", lock, shake);
		// чужой поток (главный, фаза трекера) берёт общий замок без пауз
		lock.lock();
		lock.unlock();
		assertEquals(0, shake.calls());
		AreaPhase.Result r = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
			phase.lockHandlers();
			phase.unlockHandlers();
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome());
		// взятие и отдача области (2) плюс до, после взятия и после отдачи общего замка (3)
		assertEquals(5, shake.calls());
	}

	private void mixSoak(int rounds) {
		Random rnd = new Random(42);
		AtomicLong spins = new AtomicLong();
		AtomicReference<String> bad = new AtomicReference<>();
		Set<Long> now = ConcurrentHashMap.newKeySet();
		AtomicInteger underLock = new AtomicInteger();
		for (int round = 0; round < rounds; round++) {
			List<Long> list = new ArrayList<>();
			int n = 1 + rnd.nextInt(30);
			for (int i = 0; i < n; i++) list.add(AreaGrid.key(rnd.nextInt(12) - 6, rnd.nextInt(12) - 6));
			long[] areas = list.stream().distinct().mapToLong(Long::longValue).toArray();
			int seed = rnd.nextInt();
			AreaPhase.Result r = phase.run(areas, a -> {
				for (long other : now) if (AreaGrid.conflict(a, other)) bad.compareAndSet(null, "пересечение замков");
				now.add(a);
				Random my = new Random(seed ^ a);
				for (int step = 0; step < 6; step++) {
					spins.incrementAndGet();
					switch (my.nextInt(4)) {
						case 0 -> phase.safepoint(a);
						case 1 -> {
							phase.lockHandlers();
							if (underLock.incrementAndGet() != 1) bad.compareAndSet(null, "двое под общим замком");
							if (my.nextBoolean()) phase.safepoint(a);
							underLock.decrementAndGet();
							phase.unlockHandlers();
						}
						default -> Thread.onSpinWait();
					}
				}
				now.remove(a);
			}, reqs -> {
				long before = spins.get();
				Thread.onSpinWait();
				if (spins.get() != before) bad.compareAndSet(null, "поток области работал во время точки безопасности");
				for (AreaPhase.Request q : reqs) q.result = q.what;
			}, 20 * SECOND);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome(), "раунд " + round + ": " + r.report());
		}
		assertNull(bad.get());
	}

	@Test
	void chunkMemoLivesAcrossAreasWithinPhaseAndResetsOnSafepointAndPhaseEnd() {
		phase = new AreaPhase(1, "t-memo-");
		Object store = new Object(), other = new Object();
		List<String> bad = java.util.Collections.synchronizedList(new ArrayList<>());
		// внутри одной фазы без точек безопасности памятка переживает смену области
		AreaPhase.Result r1 = phase.run(new long[] {AreaGrid.key(0, 0), AreaGrid.key(10, 0)}, a -> {
			AreaPhase.Worker w = AreaPhase.currentWorker();
			if (AreaGrid.x(a) == 0) {
				for (long k = 1; k <= 4; k++) w.chunkMemo(store, k, "чанк " + k);
				if (!"чанк 1".equals(w.chunkMemo(store, 1L))) bad.add("запись потерялась");
				if (w.chunkMemo(other, 1L) != null) bad.add("запись другого хранилища");
				w.chunkMemo(store, 5L, "чанк 5");
				if (w.chunkMemo(store, 1L) != null) bad.add("самая старая запись не вытеснена");
				if (!"чанк 5".equals(w.chunkMemo(store, 5L)) || !"чанк 2".equals(w.chunkMemo(store, 2L))) bad.add("вытеснена не та запись");
			} else {
				if (!"чанк 5".equals(w.chunkMemo(store, 5L))) bad.add("памятка не пережила смену области в той же фазе");
				phase.safepoint("сброс");
				if (w.chunkMemo(store, 5L) != null) bad.add("памятка пережила точку безопасности");
				w.chunkMemo(store, 6L, "чанк 6");
				if (!"чанк 6".equals(w.chunkMemo(store, 6L))) bad.add("после точки безопасности запись не легла");
			}
		}, reqs -> { }, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r1.outcome());
		// новая фаза — памятка обязательно пуста
		AreaPhase.Result r2 = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
			AreaPhase.Worker w = AreaPhase.currentWorker();
			if (w.chunkMemo(store, 6L) != null) bad.add("памятка пережила конец фазы");
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r2.outcome());
		assertEquals(List.of(), bad);
		// без ключа areaChunkCache кэша нет — и счётчиков тоже
		assertEquals(new AreaPhase.CacheStats(0, 0), phase.takeChunkCacheStats());
	}

	@Test
	void chunkCacheAndPhaseCachesLiveAcrossAreasAndResetOnSafepointAndPhaseEnd() {
		phase = new AreaPhase(1, "t-cache-");
		phase.chunkCache(true);
		Object store = new Object(), other = new Object();
		Object levelA = new Object(), levelB = new Object(), borderA = new Object();
		List<String> bad = java.util.Collections.synchronizedList(new ArrayList<>());
		AreaPhase.Result r1 = phase.run(new long[] {AreaGrid.key(0, 0), AreaGrid.key(10, 0)}, a -> {
			AreaPhase.Worker w = AreaPhase.currentWorker();
			if (!w.chunkCache()) bad.add("кэш не включён");
			if (AreaGrid.x(a) == 0) {
				for (long k = 1; k <= 20; k++) w.chunkMemo(store, k, "чанк " + k);
				if (!"чанк 1".equals(w.chunkMemo(store, 1L)) || !"чанк 20".equals(w.chunkMemo(store, 20L))) bad.add("запись потерялась");
				if (w.chunkMemo(other, 1L) != null) bad.add("запись другого хранилища");
				w.worldBorder(levelA, borderA);
				if (w.worldBorder(levelA) != borderA || w.worldBorder(levelB) != null) bad.add("worldBorder кэш неверен");
				w.spawnablePut(levelA, 100L, true);
				w.spawnablePut(levelA, 101L, false);
				if (w.spawnableGet(levelA, 100L) != 1 || w.spawnableGet(levelA, 101L) != -1 || w.spawnableGet(levelB, 100L) != 0) {
					bad.add("spawnable кэш неверен");
				}
			} else {
				// вторая область той же фазы видит чанки, border и spawnable первой области
				if (!"чанк 20".equals(w.chunkMemo(store, 20L))) bad.add("кэш не пережил смену области");
				if (w.worldBorder(levelA) != borderA) bad.add("worldBorder не пережил смену области");
				if (w.spawnableGet(levelA, 100L) != 1 || w.spawnableGet(levelA, 101L) != -1) bad.add("spawnable не пережил смену области");
				phase.safepoint("сброс");
				if (w.chunkMemo(store, 20L) != null) bad.add("кэш пережил точку безопасности");
				if (w.worldBorder(levelA) != null) bad.add("worldBorder пережил точку безопасности");
				if (w.spawnableGet(levelA, 100L) != 0) bad.add("spawnable пережил точку безопасности");
				w.chunkMemo(store, 21L, "чанк 21");
				if (!"чанк 21".equals(w.chunkMemo(store, 21L))) bad.add("после точки безопасности запись не легла");
				if (w.chunkMemo(store, 1L) != null) bad.add("старая запись после точки безопасности");
				w.worldBorder(levelA, borderA);
				w.spawnablePut(levelA, 200L, true);
			}
		}, reqs -> { }, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r1.outcome());
		// следующая фаза — все кэши пусты
		AreaPhase.Result r2 = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
			AreaPhase.Worker w = AreaPhase.currentWorker();
			if (w.chunkMemo(store, 21L) != null) bad.add("кэш чанков пережил конец фазы");
			if (w.worldBorder(levelA) != null) bad.add("worldBorder пережил конец фазы");
			if (w.spawnableGet(levelA, 200L) != 0) bad.add("spawnable пережил конец фазы");
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r2.outcome());
		assertEquals(List.of(), bad);
		// попаданий: 4 (чанк 1, чанк 20 в области 0; чанк 20 и чанк 21 в области 1), промахов: 21
		assertEquals(new AreaPhase.CacheStats(4, 21), phase.takeChunkCacheStats());
		assertEquals(new AreaPhase.CacheStats(0, 0), phase.takeChunkCacheStats());
	}

	@Test
	void interruptWhileWorkerActiveReportsWorkersNotStoppedAndStacks() throws Exception {
		phase = new AreaPhase(1, "t-int-");
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		Thread mainCaller = Thread.currentThread();
		AtomicReference<AreaPhase.Result> resRef = new AtomicReference<>();
		Thread runner = new Thread(() -> {
			AreaPhase.Result r = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
				started.countDown();
				try {
					release.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}, NO_PUMP, 10 * SECOND);
			resRef.set(r);
			// сбросить interrupt флаг runner'а перед завершением
			Thread.interrupted();
		}, "t-main-runner");
		runner.start();
		assertTrue(started.await(5, TimeUnit.SECONDS));
		runner.interrupt();
		runner.join(5000);
		release.countDown();
		AreaPhase.Result r = resRef.get();
		assertNotNull(r);
		assertEquals(AreaPhase.Outcome.FAILED, r.outcome());
		assertFalse(r.workersStopped());
		assertNotNull(r.report());
		assertTrue(phase.broken());
		assertFalse(mainCaller.isInterrupted());
	}

	@Test
	void forgetLevelClearsPerWorldWorkerMapsWhenIdle() {
		phase = new AreaPhase(1, "t-forget-");
		Object level = new Object();
		Object other = new Object();
		Object upd = new Object();
		Object wire = new Object();
		AreaPhase.Result r1 = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
			AreaPhase.Worker w = AreaPhase.currentWorker();
			w.neighborUpdater(level, upd);
			w.wireHandler(level, wire);
			w.precooked(level).put("k", "v");
			w.neighborUpdater(other, upd);
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r1.outcome());

		phase.forgetLevel(level);
		List<String> errs = java.util.Collections.synchronizedList(new ArrayList<>());
		AreaPhase.Result r2 = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
			AreaPhase.Worker w = AreaPhase.currentWorker();
			if (w.neighborUpdater(level) != null) errs.add("neighborUpdater not forgotten");
			if (w.wireHandler(level) != null) errs.add("wireHandler not forgotten");
			if (!w.precooked(level).isEmpty()) errs.add("precooked not forgotten");
			if (w.neighborUpdater(other) != upd) errs.add("other level evicted");
		}, NO_PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r2.outcome());
		assertEquals(List.of(), errs);
	}
}
