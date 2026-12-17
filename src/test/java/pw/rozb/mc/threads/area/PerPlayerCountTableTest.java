package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerPlayerCountTableTest {
	private static final class StubAccess implements PerPlayerCountAccess {
		private PerPlayerCountTable table;

		StubAccess(int categories) {
			this.table = new PerPlayerCountTable(categories);
		}

		@Override
		public PerPlayerCountTable rozbThreads$table() {
			return table;
		}

		@Override
		public void rozbThreads$shareFrom(PerPlayerCountAccess source) {
			this.table = source.rozbThreads$table();
		}

		@Override
		public void rozbThreads$clear() {
			this.table.clear();
		}
	}

	@Test
	void rejectsNonPositiveCategories() {
		assertThrows(IllegalArgumentException.class, () -> new PerPlayerCountTable(0));
		assertThrows(IllegalArgumentException.class, () -> new PerPlayerCountTable(-3));
	}

	@Test
	void handlesNullUnknownAndOutOfBoundsSafely() {
		PerPlayerCountTable t = new PerPlayerCountTable(8);
		Object p1 = new Object();
		Object p2 = new Object();

		assertEquals(0, t.get(null, 0));
		assertEquals(0, t.get(p1, 0));
		assertEquals(0, t.get(p1, -1));
		assertEquals(0, t.get(p1, 8));

		t.increment(null, 0);
		t.increment(p1, -1);
		t.increment(p1, 8);
		assertEquals(0, t.get(p1, 0));

		t.increment(p1, 0);
		t.increment(p1, 0);
		t.increment(p1, 3);
		t.increment(p2, 0);

		assertEquals(2, t.get(p1, 0));
		assertEquals(1, t.get(p1, 3));
		assertEquals(0, t.get(p1, 1));
		assertEquals(1, t.get(p2, 0));

		t.clear();
		assertEquals(0, t.get(p1, 0));
		assertEquals(0, t.get(p1, 3));
		assertEquals(0, t.get(p2, 0));
	}

	@Test
	void shareFromSharesLiveCountsAndClear() {
		StubAccess global = new StubAccess(4);
		StubAccess area = new StubAccess(4);
		area.rozbThreads$shareFrom(global);

		assertSame(global.rozbThreads$table(), area.rozbThreads$table());

		Object player = new Object();
		area.rozbThreads$table().increment(player, 2);
		global.rozbThreads$table().increment(player, 2);
		assertEquals(2, global.rozbThreads$table().get(player, 2));
		assertEquals(2, area.rozbThreads$table().get(player, 2));

		global.rozbThreads$clear();
		assertEquals(0, area.rozbThreads$table().get(player, 2));
	}

	@Test
	void concurrentIncrementsAreExact() throws Exception {
		int threads = 8;
		int iters = 10_000;
		PerPlayerCountTable table = new PerPlayerCountTable(4);
		Object[] players = {new Object(), new Object(), new Object()};

		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(threads);
		AtomicReference<Throwable> err = new AtomicReference<>();
		try {
			for (int t = 0; t < threads; t++) {
				pool.submit(() -> {
					ready.countDown();
					try {
						start.await();
						for (int i = 0; i < iters; i++) {
							table.increment(players[i % players.length], i % 4);
						}
					} catch (Throwable e) {
						err.compareAndSet(null, e);
					} finally {
						done.countDown();
					}
				});
			}
			assertTrue(ready.await(5, TimeUnit.SECONDS));
			start.countDown();
			assertTrue(done.await(15, TimeUnit.SECONDS));
		} finally {
			pool.shutdownNow();
		}
		assertNull(err.get());

		int total = 0;
		for (Object p : players) {
			for (int c = 0; c < 4; c++) total += table.get(p, c);
		}
		assertEquals(threads * iters, total);
	}
}
