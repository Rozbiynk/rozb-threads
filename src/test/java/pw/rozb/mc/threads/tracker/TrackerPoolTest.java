package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackerPoolTest {
	private static final long SECOND = 1_000_000_000L;
	private TrackerPool pool;

	@Test
	void oneChunkStaysOnMainAndPublishesAnEmptyRemainder() {
		pool = new TrackerPool(3, "t-", null);
		Thread main = Thread.currentThread();
		AtomicInteger calls = new AtomicInteger();
		for (int round = 0; round < 50; round++) {
			var r = pool.run("one", 7, 8, i -> {
				assertEquals(main, Thread.currentThread());
				assertTrue(TrackerPool.handlersNeedLock());
				calls.incrementAndGet();
			}, SECOND);
			assertEquals(TrackerPool.Outcome.DONE, r.outcome());
			assertEquals(1, r.mainChunks());
			assertEquals(1, r.busyThreads());
			assertEquals(0, r.leftover().length);
			assertEquals(0, r.inFlight().length);
			assertTrue(r.settled().test(6));
			assertFalse(TrackerPool.handlersNeedLock());
		}
		assertEquals(350, calls.get());
	}

	@Test
	void oneChunkFailureKeepsTheFailedItemAndSuffix() {
		pool = new TrackerPool(2, "t-", null);
		var r = pool.run("one", 8, 8, i -> {
			if (i == 5) throw new IllegalStateException();
		}, SECOND);
		assertEquals(TrackerPool.Outcome.FAILED, r.outcome());
		assertTrue(Arrays.equals(new int[] {5, 6, 7}, r.leftover()));
		assertEquals(0, r.inFlight().length);
		assertTrue(pool.dead());
	}

	@AfterEach
	void close() {
		if (pool != null) pool.close();
		// тест с таймаутом ставит общую на процесс отметку «рабочий завис» — следующим тестам она не нужна
		TrackerPool.forgetHungWorkerForTests();
	}

	@Test
	void everyTaskRunsExactlyOnce() {
		pool = new TrackerPool(4, "t-", null);
		for (int round = 0; round < 200; round++) {
			int items = 1 + round * 7 % 500;
			AtomicIntegerArray runs = new AtomicIntegerArray(items);
			TrackerPool.StepResult r = pool.run("s1", items, 1 + round % 9, runs::incrementAndGet, SECOND * 10);
			assertEquals(TrackerPool.Outcome.DONE, r.outcome());
			for (int i = 0; i < items; i++) assertEquals(1, runs.get(i), "задача " + i + " в шаге " + round);
			assertEquals(0, r.leftover().length);
			assertEquals(0, r.inFlight().length);
		}
		assertFalse(pool.dead());
	}

	@Test
	void workIsSpreadAndWorkersAreMarked() {
		pool = new TrackerPool(3, "t-", null);
		Set<String> names = ConcurrentHashMap.newKeySet();
		AtomicInteger inWorker = new AtomicInteger();
		CountDownLatch all = new CountDownLatch(4);
		// каждая задача ждёт, пока задачи не начнут все 4 потока (3 рабочих и главный) — так видно, что работают все
		TrackerPool.StepResult r = pool.run("s1", 4, 1, i -> {
			names.add(Thread.currentThread().getName());
			if (TrackerPool.inWorker()) inWorker.incrementAndGet();
			all.countDown();
			assertTrue(all.await(10, TimeUnit.SECONDS));
		}, SECOND * 20);
		assertEquals(TrackerPool.Outcome.DONE, r.outcome());
		assertEquals(4, names.size(), names.toString());
		assertEquals(3, inWorker.get());
		assertEquals(4, r.busyThreads());
		assertTrue(names.stream().filter(n -> n.startsWith("t-")).count() == 3, names.toString());
	}

	@Test
	void writesBeforeBarrierAreVisibleAfter() {
		pool = new TrackerPool(4, "t-", null);
		int[] data = new int[10_000];
		for (int round = 0; round < 50; round++) {
			int r0 = round;
			pool.run("s1", data.length, 16, i -> data[i] = i * 31 + r0, SECOND * 10);
			for (int i = 0; i < data.length; i++) assertEquals(i * 31 + r0, data[i]);
		}
	}

	@Test
	void failureStopsTheStepAndReturnsTheRest() {
		pool = new TrackerPool(2, "t-", null);
		AtomicIntegerArray runs = new AtomicIntegerArray(100);
		TrackerPool.StepResult r = pool.run("s2", 100, 10, i -> {
			if (i == 37) throw new IllegalStateException("бах");
			runs.incrementAndGet(i);
		}, SECOND * 10);
		assertEquals(TrackerPool.Outcome.FAILED, r.outcome());
		assertEquals("бах", r.error().getMessage());
		assertEquals(37, r.failedIndex());
		assertEquals(0, r.inFlight().length);
		// всё, что не выполнено, — в остатке, выполненное — нет; упавшая задача — в остатке
		boolean[] left = new boolean[100];
		for (int i : r.leftover()) left[i] = true;
		assertTrue(left[37]);
		for (int i = 0; i < 100; i++) assertEquals(left[i] ? 0 : 1, runs.get(i), "задача " + i);
		assertTrue(pool.dead());
		assertThrows(IllegalStateException.class, () -> pool.run("s3", 1, 1, i -> { }, SECOND));
	}

	@Test
	void failureInMainThreadIsCaughtToo() {
		pool = new TrackerPool(1, "t-", null);
		Thread main = Thread.currentThread();
		// рабочий ждёт, пока главный возьмёт задачу: иначе под нагрузкой рабочий успевает разобрать все 50 сам
		CountDownLatch mainTook = new CountDownLatch(1);
		TrackerPool.StepResult r = pool.run("s1", 50, 1, i -> {
			if (Thread.currentThread() == main) {
				mainTook.countDown();
				throw new RuntimeException("главный");
			}
			try {
				mainTook.await(5, java.util.concurrent.TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}, SECOND * 10);
		assertEquals(TrackerPool.Outcome.FAILED, r.outcome());
		assertEquals("главный", r.error().getMessage());
	}

	@Test
	void hangGivesTimeoutInFlightAndSettledLater() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch entered = new CountDownLatch(1);
		// рабочий «зависает» на первой своей задаче
		pool = new TrackerPool(1, "t-", null);
		AtomicIntegerArray runs = new AtomicIntegerArray(10);
		Thread main = Thread.currentThread();
		// главный не начинает свою долю, пока рабочий не взял свой кусок (иначе главный успел бы взять оба)
		TrackerPool.StepResult r = pool.run("s2", 10, 5, i -> {
			if (Thread.currentThread() != main && entered.getCount() == 1) {
				entered.countDown();
				release.await();
			}
			if (Thread.currentThread() == main) entered.await();
			runs.incrementAndGet(i);
		}, 200_000_000L);
		assertEquals(TrackerPool.Outcome.TIMEOUT, r.outcome());
		assertEquals(5, r.inFlight().length);
		int first = r.inFlight()[0];
		assertTrue(first == 0 || first == 5, Arrays.toString(r.inFlight()));
		assertEquals(0, r.leftover().length);
		assertFalse(r.settled().test(first));
		int other = first == 0 ? 5 : 0;
		for (int i = other; i < other + 5; i++) assertEquals(1, runs.get(i));
		assertTrue(pool.dead());
		release.countDown();
		long end = System.nanoTime() + 10 * SECOND;
		while (!r.settled().test(first) && System.nanoTime() < end) Thread.sleep(5);
		assertTrue(r.settled().test(first));
		// после отмены рабочий доделывает только текущую задачу, следующие задачи куска не начинает
		assertEquals(1, runs.get(first));
		for (int i = first + 1; i < first + 5; i++) assertEquals(0, runs.get(i), "задача " + i);
	}

	@Test
	void handlersLockIsTakenByEveryoneInsideAStep() {
		// не зависеть от тестов с таймаутом, которые шли раньше (в том числе в других классах)
		TrackerPool.forgetHungWorkerForTests();
		pool = new TrackerPool(2, "t-", null);
		Thread main = Thread.currentThread();
		AtomicInteger mainInStep = new AtomicInteger(), workerInStep = new AtomicInteger(), noLock = new AtomicInteger();
		assertFalse(TrackerPool.handlersNeedLock());
		pool.run("s3", 200, 1, i -> {
			if (!TrackerPool.handlersNeedLock()) noLock.incrementAndGet();
			else if (Thread.currentThread() == main) mainInStep.incrementAndGet();
			else workerInStep.incrementAndGet();
		}, SECOND * 10);
		assertEquals(0, noLock.get());
		assertTrue(mainInStep.get() + workerInStep.get() == 200);
		// вне шага главный работает один — замок не нужен
		assertFalse(TrackerPool.handlersNeedLock());
	}

	@Test
	void mainFaultFiresOnceFromPhase() {
		assertEquals(new TrackerDebug.Trigger("m", 7, 0), TrackerDebug.parse("m@7", false));
		assertEquals(null, TrackerDebug.parse("m@7:100", true));
		TrackerDebug d = new TrackerDebug(TrackerDebug.parse("m@7", false), null, 0);
		d.phase(6);
		d.mainFault("проигрывание");
		d.phase(7);
		assertThrows(IllegalStateException.class, () -> d.mainFault("проигрывание"));
		d.mainFault("проигрывание");
	}

	@Test
	void emptyStepIsDone() {
		pool = new TrackerPool(2, "t-", null);
		TrackerPool.StepResult r = pool.run("s1", 0, 1, i -> { throw new AssertionError(); }, SECOND);
		assertEquals(TrackerPool.Outcome.DONE, r.outcome());
		assertEquals(0, r.busyThreads());
	}

	@Test
	void hookRunsOnlyInWorkers() {
		Set<String> hooked = ConcurrentHashMap.newKeySet();
		pool = new TrackerPool(2, "w-", (step, i) -> hooked.add(Thread.currentThread().getName()));
		pool.run("s1", 1000, 1, i -> { }, SECOND * 10);
		assertTrue(hooked.stream().allMatch(n -> n.startsWith("w-")), hooked.toString());
	}

	@Test
	void debugTriggersParseAndFireOnce() throws Exception {
		assertEquals(new TrackerDebug.Trigger("s1", 600, 0), TrackerDebug.parse("s1@600", false));
		assertEquals(new TrackerDebug.Trigger("s2", 5, 20000), TrackerDebug.parse(" s2@5:20000 ", true));
		for (String bad : new String[] {"", "s4@1", "s1@", "s1@x", "s1@5:7", "s1", "@5", "s1@-1"}) {
			assertEquals(null, TrackerDebug.parse(bad, false), bad);
		}
		assertEquals(null, TrackerDebug.parse("s2@5", true));
		assertEquals(null, TrackerDebug.parse("s2@5:0", true));
		TrackerDebug d = new TrackerDebug(TrackerDebug.parse("s2@10", false), null, 0);
		d.phase(9);
		d.beforeTask("s2 тик", 0);
		d.phase(10);
		d.beforeTask("s1 игроки", 0);
		assertThrows(IllegalStateException.class, () -> d.beforeTask("s2 тик", 3));
		d.beforeTask("s2 тик", 4); // второй раз — нет
	}

	@Test
	void playerActionsEncodeInOrder() {
		PlayerActions a = new PlayerActions();
		Object t1 = new Object(), t2 = new Object();
		a.handle(5, false, true);
		a.remove(t1);
		a.handle(0, true, false);
		a.remove(t2);
		for (int i = 0; i < 200; i++) a.handle(i, i % 2 == 0, i % 3 == 0);
		assertEquals(204, a.size());
		assertEquals(2, a.removes());
		int act = a.act(0);
		assertFalse(PlayerActions.isRemove(act));
		assertEquals(5, PlayerActions.slot(act));
		assertTrue(PlayerActions.isFlip(act));
		assertFalse(PlayerActions.isNew(act));
		assertTrue(PlayerActions.isRemove(a.act(1)));
		assertTrue(a.removed(a.act(1)) == t1);
		assertTrue(PlayerActions.isNew(a.act(2)));
		assertTrue(a.removed(a.act(3)) == t2);
		assertEquals(199, PlayerActions.slot(a.act(203)));
		assertEquals(1 + 67, a.flips());
		// изменения — по порядку: смена (0), убрать (1), новый (2), убрать (3), дальше «новый или смена»
		assertEquals(0, a.changeAt(0));
		assertEquals(1, a.changeAt(1));
		assertEquals(2, a.changeAt(2));
		assertEquals(3, a.changeAt(3));
		int expected = 4;
		for (int i = 0; i < 200; i++) if (i % 2 == 0 || i % 3 == 0) expected++;
		assertEquals(expected, a.changeCount());
		for (int c = 4; c < a.changeCount(); c++) {
			int ch = a.act(a.changeAt(c));
			assertTrue(PlayerActions.isNew(ch) || PlayerActions.isFlip(ch));
		}
		a.clear();
		assertEquals(0, a.size());
		assertEquals(0, a.removes());
		assertEquals(0, a.flips());
		assertThrows(IllegalArgumentException.class, () -> a.handle(-1, false, false));
	}

	@Test
	void dispatchCountersAddUp() {
		pool = new TrackerPool(3, "t-", null);
		for (int round = 0; round < 100; round++) {
			int items = 1 + round * 13 % 700;
			int chunk = 1 + round % 17;
			TrackerPool.StepResult r = pool.run("s", items, chunk, i -> { }, SECOND * 10);
			assertEquals(TrackerPool.Outcome.DONE, r.outcome());
			assertEquals((items + chunk - 1) / chunk, r.chunks());
			assertEquals(chunk, r.chunk());
			assertTrue(r.mainChunks() >= 0 && r.mainChunks() <= r.chunks(), "куски главного " + r.mainChunks());
			assertTrue(r.mainNanos() >= 0);
			// рабочие не взяли ни куска — задержки нет; взяли — она есть
			if (r.mainChunks() == r.chunks()) assertEquals(-1, r.wakeNanos());
			else assertTrue(r.wakeNanos() >= 0);
		}
		TrackerPool.StepResult empty = pool.run("s", 0, 4, i -> { }, SECOND);
		assertEquals(0, empty.chunks());
		assertEquals(-1, empty.wakeNanos());
	}

	@Test
	void workersReportFirstClaim() {
		pool = new TrackerPool(2, "t-", null);
		CountDownLatch all = new CountDownLatch(3);
		// каждая задача ждёт, пока задачи начнут все три потока: рабочие обязательно берут куски
		TrackerPool.StepResult r = pool.run("s", 3, 1, i -> {
			all.countDown();
			assertTrue(all.await(10, TimeUnit.SECONDS));
		}, SECOND * 20);
		assertEquals(TrackerPool.Outcome.DONE, r.outcome());
		assertEquals(1, r.mainChunks());
		assertTrue(r.wakeNanos() >= 0);
	}

	@Test
	void spinningWorkersRunEveryTaskOnceAndStop() throws InterruptedException {
		pool = new TrackerPool(4, "spin-", null, 300_000L);
		for (int round = 0; round < 300; round++) {
			if (round % 3 == 0) pool.prewake();
			int items = 1 + round * 11 % 400;
			AtomicIntegerArray runs = new AtomicIntegerArray(items);
			TrackerPool.StepResult r = pool.run("s", items, 1 + round % 5, runs::incrementAndGet, SECOND * 10);
			assertEquals(TrackerPool.Outcome.DONE, r.outcome());
			for (int i = 0; i < items; i++) assertEquals(1, runs.get(i), "задача " + i + " в шаге " + round);
			if (round % 50 == 0) Thread.sleep(2); // ожидание кончилось — рабочие заснули и будятся снова
		}
		pool.close();
		long deadline = System.nanoTime() + SECOND * 10;
		while (spinThreadsAlive() && System.nanoTime() < deadline) Thread.sleep(5);
		assertFalse(spinThreadsAlive(), "рабочие с ожиданием не завершились после close");
	}

	private static boolean spinThreadsAlive() {
		for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().startsWith("spin-") && t.isAlive()) return true;
		return false;
	}

	@Test
	void cancelDuringBeforeTaskHookSkipsTaskExecution() {
		CountDownLatch hookEntered = new CountDownLatch(1);
		CountDownLatch allowHookExit = new CountDownLatch(1);
		AtomicIntegerArray ran = new AtomicIntegerArray(8);
		Thread main = Thread.currentThread();
		pool = new TrackerPool(1, "cancel-hook-", (step, i) -> {
			if (hookEntered.getCount() == 1) {
				hookEntered.countDown();
				try {
					allowHookExit.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
		});
		TrackerPool.StepResult r = pool.run("s1", 8, 4, i -> {
			if (Thread.currentThread() == main) {
				try {
					hookEntered.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			ran.incrementAndGet(i);
		}, SECOND / 20);
		assertEquals(TrackerPool.Outcome.TIMEOUT, r.outcome());
		int workerStart = r.inFlight()[0];
		allowHookExit.countDown();
		long deadline = System.nanoTime() + SECOND * 2;
		while (!r.settled().test(workerStart) && System.nanoTime() < deadline) Thread.onSpinWait();
		assertEquals(0, ran.get(workerStart), "задача не должна выполняться после отмены в beforeTask");
	}
}
