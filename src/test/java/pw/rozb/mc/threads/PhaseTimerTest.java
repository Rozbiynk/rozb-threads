package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhaseTimerTest {
	private static final long S = 1_000_000_000L;
	private static final long MS = 1_000_000L;

	@Test
	void countsSumAndMax() {
		AtomicLong now = new AtomicLong(100 * S);
		PhaseTimer t = new PhaseTimer(now::get);
		t.record("areas", 2 * MS);
		t.record("areas", 6 * MS);
		t.record("tracker", MS);
		Map<String, PhaseTimer.Stats> s = t.snapshot();
		assertEquals(List.of("areas", "tracker"), new ArrayList<>(s.keySet()));
		PhaseTimer.Stats a = s.get("areas");
		assertEquals(2, a.count());
		assertEquals(8 * MS, a.sumNanos());
		assertEquals(6 * MS, a.maxNanos());
		assertEquals(4.0, a.avgMs(), 1e-9);
		assertEquals(6.0, a.maxMs(), 1e-9);
	}

	@Test
	void windowSlidesOneMinute() {
		AtomicLong now = new AtomicLong(1000 * S);
		PhaseTimer t = new PhaseTimer(now::get);
		t.record("p", 10 * MS);              // секунда 1000
		now.set(1030 * S);
		t.record("p", 2 * MS);               // секунда 1030
		now.set(1059 * S);
		assertEquals(2, t.snapshot().get("p").count());
		now.set(1060 * S);                    // секунда 1000 вышла из окна (1001..1060)
		PhaseTimer.Stats s = t.snapshot().get("p");
		assertEquals(1, s.count());
		assertEquals(2 * MS, s.maxNanos());   // максимум старой секунды не держится
		now.set(1090 * S);                    // и секунда 1030 вышла
		assertTrue(t.snapshot().isEmpty());
	}

	@Test
	void staleBucketIsResetOnReuse() {
		AtomicLong now = new AtomicLong(5 * S);
		PhaseTimer t = new PhaseTimer(now::get);
		t.record("p", 50 * MS);
		now.set(65 * S);                      // та же ячейка (5 и 65 по модулю 60)
		t.record("p", MS);
		PhaseTimer.Stats s = t.snapshot().get("p");
		assertEquals(1, s.count());
		assertEquals(MS, s.sumNanos());
		assertEquals(MS, s.maxNanos());
	}

	@Test
	void negativeClockAndDurationsAreSafe() {
		AtomicLong now = new AtomicLong(-30 * S);
		PhaseTimer t = new PhaseTimer(now::get);
		t.record("p", -5);
		t.record("p", 3);
		PhaseTimer.Stats s = t.snapshot().get("p");
		assertEquals(2, s.count());
		assertEquals(3, s.sumNanos());
		assertEquals(3, s.maxNanos());
	}

	@Test
	void emptyAndBadNames() {
		PhaseTimer t = new PhaseTimer();
		assertTrue(t.snapshot().isEmpty());
		assertThrows(IllegalArgumentException.class, () -> t.record(null, 1));
		assertThrows(IllegalArgumentException.class, () -> t.record(" ", 1));
		assertEquals(0, new PhaseTimer.Stats(0, 0, 0).avgMs());
	}

	@Test
	void snapshotIsUnmodifiable() {
		PhaseTimer t = new PhaseTimer();
		t.record("p", 1);
		assertThrows(UnsupportedOperationException.class, () -> t.snapshot().put("x", new PhaseTimer.Stats(1, 1, 1)));
	}

	@Test
	void concurrentWritersLoseNothing() throws Exception {
		AtomicLong now = new AtomicLong(7 * S);
		PhaseTimer t = new PhaseTimer(now::get);
		int threads = 8, per = 20_000;
		ExecutorService ex = Executors.newFixedThreadPool(threads);
		CountDownLatch go = new CountDownLatch(1);
		for (int i = 0; i < threads; i++) {
			final int id = i;
			ex.submit(() -> {
				go.await();
				for (int n = 0; n < per; n++) t.record(n % 2 == 0 ? "a" : "b", id + 1);
				return null;
			});
		}
		go.countDown();
		ex.shutdown();
		assertTrue(ex.awaitTermination(30, TimeUnit.SECONDS));
		Map<String, PhaseTimer.Stats> s = t.snapshot();
		assertEquals((long) threads * per / 2, s.get("a").count());
		assertEquals((long) threads * per / 2, s.get("b").count());
		assertEquals(threads, s.get("a").maxNanos());
		assertEquals((long) per / 2 * (threads * (threads + 1) / 2), s.get("a").sumNanos());
	}
}
