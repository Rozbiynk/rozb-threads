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
	void mapValuesCollectionAndIterator() {
		ConcurrentLong2ObjectMap<String> m = new ConcurrentLong2ObjectMap<>();
		var vals = m.values();
		assertTrue(vals.isEmpty());
		assertEquals(0, vals.size());
		assertFalse(vals.iterator().hasNext());
		org.junit.jupiter.api.Assertions.assertThrows(java.util.NoSuchElementException.class, () -> vals.iterator().next());

		m.put(1L, "one");
		m.put(2L, "two");
		m.put(3L, "three");
		assertFalse(vals.isEmpty());
		assertEquals(3, vals.size());
		assertTrue(vals.contains("two"));
		assertFalse(vals.contains("four"));

		java.util.Set<String> seen = new java.util.HashSet<>();
		var it = vals.iterator();
		while (it.hasNext()) {
			String v = it.next();
			seen.add(v);
			if ("two".equals(v)) {
				it.remove();
				org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, it::remove);
			}
		}
		assertEquals(java.util.Set.of("one", "two", "three"), seen);
		assertEquals(2, m.size());
		assertEquals(2, vals.size());
		assertNull(m.get(2L));
		assertFalse(vals.contains("two"));

		vals.clear();
		assertTrue(m.isEmpty());
		assertTrue(vals.isEmpty());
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

	/**
	 * Многопоточный стресс-тест примитивной {@link ConcurrentLong2ObjectMap}: одновременные чтения без блокировок,
	 * записи с множественными расширениями таблицы (resize), удаления, {@code computeIfAbsent} и обход {@code entrySet}.
	 * Постоянные ключи не должны пропадать ни на одном чтении, итоговый размер и содержимое обязаны сойтись точно.
	 */
	@Test
	void primitiveMapStressWithConcurrentResizeAndReads() throws Exception {
		ConcurrentLong2ObjectMap<String> m = new ConcurrentLong2ObjectMap<>();
		for (long k = 0; k < 500; k++) m.put(k, "fixed-" + k);
		AtomicReference<Throwable> err = new AtomicReference<>();
		CountDownLatch stop = new CountDownLatch(1);
		Thread[] readers = new Thread[4];
		for (int r = 0; r < readers.length; r++) {
			readers[r] = new Thread(() -> {
				try {
					while (stop.getCount() > 0) {
						for (long k = 0; k < 500; k++) {
							String v = m.get(k);
							if (!("fixed-" + k).equals(v)) throw new AssertionError("пропал ключ " + k + ": " + v);
							if (!m.containsKey(k)) throw new AssertionError("containsKey false для " + k);
						}
						int seen = 0;
						for (var e : m.long2ObjectEntrySet()) {
							if (e.getValue() == null) throw new AssertionError("null в entrySet");
							seen++;
						}
						if (seen < 500) throw new AssertionError("entrySet потерял постоянные ключи: " + seen);
					}
				} catch (Throwable t) {
					err.compareAndSet(null, t);
				}
			});
			readers[r].start();
		}
		Thread[] writers = new Thread[4];
		for (int w = 0; w < writers.length; w++) {
			long base = 100_000L * (w + 1);
			writers[w] = new Thread(() -> {
				try {
					for (int i = 0; i < 6_000; i++) {
						long k = base + i;
						m.put(k, "v" + k);
						if ((i & 1) == 0) m.remove(k);
						else m.computeIfAbsent(k + 50_000, key -> "c" + key);
					}
					for (int i = 0; i < 6_000; i++) {
						long k = base + i;
						if ((i & 1) != 0) {
							if (!("v" + k).equals(m.remove(k))) throw new AssertionError("не удалился " + k);
							if (!("c" + (k + 50_000)).equals(m.remove(k + 50_000))) throw new AssertionError("не удалился c " + k);
						}
					}
				} catch (Throwable t) {
					err.compareAndSet(null, t);
				}
			});
			writers[w].start();
		}
		for (Thread t : writers) t.join();
		stop.countDown();
		for (Thread t : readers) t.join();
		assertNull(err.get());
		assertEquals(500, m.size());
		for (long k = 0; k < 500; k++) assertEquals("fixed-" + k, m.get(k));
	}

	/**
	 * {@link SectionColumnMask}: порядок обхода обязан совпадать с ванильной сортировкой {@code SectionPos.asLong}
	 * (сначала {@code 0..+∞} по возрастанию, затем {@code -∞..-1} по возрастанию), включая границы {@code -33/-32/-1/0/31/32}.
	 */
	@Test
	void sectionColumnMaskMatchesVanillaOrderAndBounds() {
		SectionColumnMask col = new SectionColumnMask();
		int[] ys = {-100, -33, -32, -4, -1, 0, 1, 15, 31, 32, 80};
		for (int y : ys) col.add(y);
		// повторное добавление идемпотентно
		col.add(-33);
		col.add(32);
		col.add(0);

		java.util.List<Integer> got = new java.util.ArrayList<>();
		assertTrue(col.forEachInRange(-200, 200, y -> { got.add(y); return true; }));
		assertEquals(java.util.List.of(0, 1, 15, 31, 32, 80, -100, -33, -32, -4, -1), got);

		// узкий диапазон через 0
		got.clear();
		assertTrue(col.forEachInRange(-5, 16, y -> { got.add(y); return true; }));
		assertEquals(java.util.List.of(0, 1, 15, -4, -1), got);

		// только отрицательные
		got.clear();
		assertTrue(col.forEachInRange(-40, -1, y -> { got.add(y); return true; }));
		assertEquals(java.util.List.of(-33, -32, -4, -1), got);

		// досрочная остановка
		got.clear();
		assertFalse(col.forEachInRange(-200, 200, y -> { got.add(y); return got.size() < 3; }));
		assertEquals(java.util.List.of(0, 1, 15), got);

		// удаление всех элементов возвращает true на последнем
		for (int i = 0; i < ys.length; i++) {
			boolean empty = col.remove(ys[i]);
			assertEquals(i == ys.length - 1, empty, "after removing " + ys[i]);
		}
		assertTrue(col.isEmpty());
	}
}
