package pw.rozb.mc.threads.area.util;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrentCollectionsTest {
	@Test
	void mapBasics() {
		ConcurrentLong2ObjectMap<String> m = new ConcurrentLong2ObjectMap<>();
		assertNull(m.get(5L));
		assertNull(m.put(5L, "a"));
		assertEquals("a", m.put(5L, "b"));
		assertEquals("b", m.get(5L));
		assertTrue(m.containsKey(5L));
		int[] calls = {0};
		assertEquals("b", m.computeIfAbsent(5L, (long k) -> { calls[0]++; return "x"; }));
		assertEquals("c", m.computeIfAbsent(-7L, (long k) -> { calls[0]++; return "c"; }));
		assertEquals(1, calls[0]);
		assertEquals(2, m.size());
		LongArrayList keys = new LongArrayList();
		m.keySet().forEach((long k) -> keys.add(k));
		keys.sort(null);
		assertEquals(LongArrayList.of(-7L, 5L), keys);
		assertEquals("b", m.remove(5L));
		assertNull(m.remove(5L));
		assertEquals(1, m.size());
	}

	@Test
	void sortedSetOrderAndViews() {
		ConcurrentLongSortedSet s = new ConcurrentLongSortedSet();
		for (long k : new long[]{30, -5, 10, 20, Long.MIN_VALUE, Long.MAX_VALUE}) assertTrue(s.add(k));
		assertFalse(s.add(10));
		assertEquals(6, s.size());
		assertEquals(Long.MIN_VALUE, s.firstLong());
		assertEquals(Long.MAX_VALUE, s.lastLong());
		LongSortedSet sub = s.subSet(10, 30);
		LongArrayList got = new LongArrayList();
		for (LongIterator it = sub.iterator(); it.hasNext(); ) got.add(it.nextLong());
		assertEquals(LongArrayList.of(10L, 20L), got);
		assertEquals(2, sub.size());
		assertTrue(s.remove(20));
		assertFalse(s.contains(20));
		assertEquals(1, s.subSet(10, 30).size());
		got.clear();
		for (LongIterator it = s.iterator(10); it.hasNext(); ) got.add(it.nextLong());
		assertEquals(LongArrayList.of(30L, Long.MAX_VALUE), got);
	}

	/** Обход диапазона одним потоком, пока другие добавляют и удаляют ключи вне него: ни исключений, ни пропусков. */
	@Test
	void rangeScanUnderConcurrentWrites() throws Exception {
		ConcurrentLongSortedSet s = new ConcurrentLongSortedSet();
		ConcurrentLong2ObjectMap<Long> m = new ConcurrentLong2ObjectMap<>();
		for (long k = 1000; k < 1100; k++) { s.add(k); m.put(k, Long.valueOf(k)); }
		AtomicReference<Throwable> err = new AtomicReference<>();
		CountDownLatch stop = new CountDownLatch(1);
		Thread[] writers = new Thread[3];
		for (int w = 0; w < writers.length; w++) {
			long base = 10_000L * (w + 1);
			writers[w] = new Thread(() -> {
				try {
					for (long i = 0; stop.getCount() > 0; i++) {
						long k = base + (i % 5000);
						s.add(k); m.put(k, Long.valueOf(k));
						s.remove(k); m.remove(k);
						s.add(-k);
						s.remove(-k);
					}
				} catch (Throwable t) {
					err.set(t);
				}
			});
			writers[w].start();
		}
		try {
			for (int round = 0; round < 20_000; round++) {
				int n = 0;
				for (LongIterator it = s.subSet(1000, 1100).iterator(); it.hasNext(); ) {
					long k = it.nextLong();
					assertEquals(k, m.get(k).longValue());
					n++;
				}
				assertEquals(100, n);
			}
		} finally {
			stop.countDown();
			for (Thread t : writers) t.join();
		}
		assertNull(err.get());
	}
}
