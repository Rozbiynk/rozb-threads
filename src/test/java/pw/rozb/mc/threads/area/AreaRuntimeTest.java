package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaRuntimeTest {
	private static final long SECOND = 1_000_000_000L;
	/** Как {@link AreaRuntime#pump}: запрос-работа исполняется главным потоком. */
	private static final AreaPhase.Pump PUMP = reqs -> {
		for (AreaPhase.Request q : reqs) if (q.what instanceof Runnable r) r.run();
	};
	private AreaPhase phase;

	@AfterEach
	void close() {
		if (phase != null) phase.close();
	}

	@Test
	void onMainRunsOnMainThreadAndReturnsResult() {
		phase = new AreaPhase(3, "t-run-");
		Thread main = Thread.currentThread();
		ConcurrentLinkedQueue<Object[]> seen = new ConcurrentLinkedQueue<>();
		long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(5, 0), AreaGrid.key(0, 5), AreaGrid.key(5, 5)};
		AreaPhase.Result r = phase.run(areas, a -> {
			Thread worker = Thread.currentThread();
			Object[] got = AreaRuntime.onMain(phase, () -> new Object[] {Thread.currentThread(), a});
			seen.add(new Object[] {worker, got[0], got[1], a});
			// работа без результата
			assertNull(AreaRuntime.onMain(phase, () -> null));
		}, PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome(), String.valueOf(r.error()));
		assertEquals(4, seen.size());
		for (Object[] s : seen) {
			assertNotSame(main, s[0]);
			assertSame(main, s[1]);
			assertEquals(s[3], s[2]);
		}
		assertEquals(8, r.requests());
	}

	@Test
	void exceptionComesBackToTheAreaThread() {
		phase = new AreaPhase(2, "t-run-");
		AtomicInteger caught = new AtomicInteger();
		AreaPhase.Result r = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> {
			try {
				AreaRuntime.onMain(phase, () -> {
					throw new IllegalArgumentException("из работы главного потока");
				});
			} catch (IllegalArgumentException e) {
				// исключение пришло потоку области, а не сломало прокачку: фаза продолжается
				if (Thread.currentThread() instanceof AreaPhase.Worker) caught.incrementAndGet();
			}
			assertEquals("дальше", AreaRuntime.onMain(phase, () -> "дальше"));
		}, PUMP, 10 * SECOND);
		assertEquals(AreaPhase.Outcome.DONE, r.outcome(), String.valueOf(r.error()));
		assertEquals(1, caught.get());
		assertTrue(!phase.broken());
	}

	@Test
	void checkedExceptionIsNotWrapped() {
		phase = new AreaPhase(1, "t-run-");
		AreaPhase.Result r = phase.run(new long[] {AreaGrid.key(0, 0)}, a -> AreaRuntime.onMain(phase, () -> {
			throw AreaRuntimeTest.<RuntimeException>sneak(new java.io.IOException("как есть"));
		}), PUMP, 10 * SECOND);
		// работа области упала тем же исключением, каким упала бы без точки безопасности
		assertEquals(AreaPhase.Outcome.FAILED, r.outcome());
		assertTrue(r.error() instanceof java.io.IOException, String.valueOf(r.error()));
	}

	@Test
	void chunkCacheLine() {
		assertEquals("Кэш чанков потоков областей (areaChunkCache): попаданий 3, промахов 1, доля попаданий 75.0 %",
			AreaRuntime.chunkCacheLine(new AreaPhase.CacheStats(3, 1)));
		assertTrue(AreaRuntime.chunkCacheLine(new AreaPhase.CacheStats(0, 0)).endsWith("доля попаданий —"));
	}

	@SuppressWarnings("unchecked")
	private static <E extends Throwable> E sneak(Throwable t) throws E {
		throw (E) t;
	}
}
