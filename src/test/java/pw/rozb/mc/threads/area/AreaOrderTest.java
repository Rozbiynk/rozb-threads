package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.function.LongToIntFunction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaOrderTest {
	@Test
	void heavyFirstKeepsOrderOfEqualWeights() {
		long[] areas = {10, 20, 30, 40, 50};
		int[] w = {3, 7, 3, 9, 7};
		long[] out = AreaOrder.heavyFirst(areas, a -> w[(int) (a / 10) - 1]);
		assertArrayEquals(new long[] {40, 20, 50, 10, 30}, out);
	}

	@Test
	void shortListsUntouched() {
		long[] one = {5};
		assertArrayEquals(new long[] {5}, AreaOrder.heavyFirst(one, a -> 1));
		assertArrayEquals(new long[0], AreaOrder.heavyFirst(new long[0], a -> 1));
		Long2LongOpenHashMap own = new Long2LongOpenHashMap();
		assertArrayEquals(new long[] {5}, AreaOrder.byTime(one, null, a -> 1, own));
		assertArrayEquals(new long[0], AreaOrder.byTime(new long[0], null, a -> 1, own));
	}

	@Test
	void negativeWeightCountsAsZero() {
		long[] out = AreaOrder.heavyFirst(new long[] {1, 2, 3}, a -> a == 2 ? -5 : (int) a);
		assertArrayEquals(new long[] {3, 1, 2}, out);
	}

	/** Порядок до ключа areaOrderByTime — для сверки: при выключенном ключе фаза идёт через heavyFirst. */
	private static long[] oldHeavyFirst(long[] areas, LongToIntFunction weight) {
		int n = areas.length;
		if (n < 2) return areas;
		long[] keys = new long[n];
		for (int i = 0; i < n; i++) keys[i] = ((long) (Integer.MAX_VALUE - Math.max(0, weight.applyAsInt(areas[i]))) << 32) | i;
		Arrays.sort(keys);
		long[] out = new long[n];
		for (int i = 0; i < n; i++) out[i] = areas[(int) keys[i]];
		return out;
	}

	@Test
	void heavyFirstSameAsBeforeTimeKey() {
		Random r = new Random(61);
		for (int round = 0; round < 200; round++) {
			int n = r.nextInt(60);
			long[] areas = new long[n];
			int[] w = new int[n];
			for (int i = 0; i < n; i++) {
				areas[i] = AreaGrid.key(r.nextInt(20) - 10, r.nextInt(20) - 10);
				w[i] = r.nextInt(8) - 1;
			}
			LongToIntFunction weight = a -> {
				for (int i = 0; i < n; i++) if (areas[i] == a) return w[i];
				return 0;
			};
			assertArrayEquals(oldHeavyFirst(areas, weight), AreaOrder.heavyFirst(areas, weight));
		}
	}

	private static Long2LongOpenHashMap times(long... pairs) {
		Long2LongOpenHashMap m = new Long2LongOpenHashMap();
		for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
		return m;
	}

	/** Области далеко друг от друга (соседей по 3×3 нет): k-я — на x = 10k. */
	private static long far(int k) {
		return AreaGrid.key(10 * k, 0);
	}

	@Test
	void villagersBeforeCrowdOfItems() {
		long base = far(0), items = far(1), cows = far(2);
		long[] areas = {items, cows, base};
		// база: 40 жителей, 12,6 мс; предметы: 300 штук, 1,5 мс; коровы: 80, 0,8 мс
		LongToIntFunction c = a -> a == items ? 300 : a == cows ? 80 : a == base ? 40 : 0;
		assertArrayEquals(new long[] {items, cows, base}, AreaOrder.heavyFirst(areas, c));
		Long2LongOpenHashMap last = times(base, 12_600_000, items, 1_500_000, cows, 800_000);
		assertArrayEquals(new long[] {base, items, cows}, AreaOrder.byTime(areas, last, c, new Long2LongOpenHashMap()));
	}

	@Test
	void newAreaEstimatedByAverageTimePerEntity() {
		long a = far(0), b = far(1), fresh = far(2), small = far(3);
		// с записью: 10 сущностей за 1000 нс и 10 за 3000 — в среднем 200 нс на сущность
		Long2LongOpenHashMap last = times(a, 1000, b, 3000);
		LongToIntFunction c = x -> x == a || x == b ? 10 : x == fresh ? 12 : x == small ? 2 : 0;
		// новая толпа: 12 × 200 = 2400 — между b (3000) и a (1000); маленькая новая: 400 — в конце
		long[] out = AreaOrder.byTime(new long[] {small, a, fresh, b}, last, c, new Long2LongOpenHashMap());
		assertArrayEquals(new long[] {b, fresh, a, small}, out);
	}

	@Test
	void firstTickFallsBackToCount() {
		long[] areas = {far(0), far(1), far(2), far(3), far(4)};
		int[] w = {3, 7, 3, 9, 7};
		LongToIntFunction c = a -> w[AreaGrid.x(a) / 10];
		long[] byCount = AreaOrder.heavyFirst(areas, c);
		assertArrayEquals(byCount, AreaOrder.byTime(areas, null, c, new Long2LongOpenHashMap()));
		assertArrayEquals(byCount, AreaOrder.byTime(areas, new Long2LongOpenHashMap(), c, new Long2LongOpenHashMap()));
		// записи прошлого тика у других областей (ушедшая толпа) порядок не меняют
		assertArrayEquals(byCount, AreaOrder.byTime(areas, times(far(9), 5_000_000), c, new Long2LongOpenHashMap()));
	}

	@Test
	void equalTimesKeepOrder() {
		long[] areas = {far(0), far(1), far(2), far(3)};
		Long2LongOpenHashMap last = times(far(0), 500, far(1), 700, far(2), 500, far(3), 700);
		assertArrayEquals(new long[] {far(1), far(3), far(0), far(2)}, AreaOrder.byTime(areas, last, a -> 1, new Long2LongOpenHashMap()));
	}

	@Test
	void ownMapIsReusedBetweenCalls() {
		Long2LongOpenHashMap own = new Long2LongOpenHashMap();
		long a = AreaGrid.key(0, 0), b = AreaGrid.key(1, 0), c = AreaGrid.key(20, 0);
		AreaOrder.byTime(new long[] {a, b}, times(a, 9_000, b, 9_000), x -> 1, own);
		// сосед b из прошлого вызова не должен поднять a
		assertArrayEquals(new long[] {c, a}, AreaOrder.byTime(new long[] {a, c}, times(a, 1_000, c, 2_000), x -> 1, own));
	}

	@Test
	void neighbourChainStartsBeforeLoneAreasOfSameWeight() {
		// одиночные 6 и 6, пара соседей 5 + 5 (замки пересекаются — идут подряд), два потока
		long lone1 = far(0), lone2 = far(1), b = AreaGrid.key(50, 0), c = AreaGrid.key(51, 0);
		long[] areas = {lone1, lone2, b, c};
		Long2LongOpenHashMap last = times(lone1, 6, lone2, 6, b, 5, c, 5);
		long[] simple = AreaOrder.heavyFirst(areas, a -> (int) last.get(a));
		long[] chains = AreaOrder.byTime(areas, last, a -> 1, new Long2LongOpenHashMap());
		assertArrayEquals(new long[] {b, c, lone1, lone2}, chains);
		assertEquals(16, makespan(simple, last, 2));
		assertEquals(12, makespan(chains, last, 2));
	}

	@Test
	void heaviestOfChainGoesFirst() {
		// горячая область 12,6 и восемь лёгких соседей по 0,4: сосед видит горячую в своём окне, но горячая — первой
		long hot = AreaGrid.key(0, 0);
		List<Long> list = new ArrayList<>();
		Long2LongOpenHashMap last = new Long2LongOpenHashMap();
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				long a = AreaGrid.key(dx, dz);
				list.add(a);
				last.put(a, a == hot ? 12_600_000 : 400_000);
			}
		}
		long[] areas = list.stream().mapToLong(Long::longValue).toArray();
		long[] out = AreaOrder.byTime(areas, last, a -> 1, new Long2LongOpenHashMap());
		assertEquals(hot, out[0]);
	}

	@Test
	void timeOrderNotWorseThanCountOnVillagerBase() {
		// «фермы»: база жителей (мало сущностей, долго) и лёгкие области с толпами вокруг; шесть потоков
		for (int seed = 0; seed < 50; seed++) {
			Random r = new Random(seed);
			long hot = AreaGrid.key(r.nextInt(8) - 4, r.nextInt(8) - 4);
			Long2LongOpenHashMap last = new Long2LongOpenHashMap();
			Long2LongOpenHashMap count = new Long2LongOpenHashMap();
			last.put(hot, 12_600);
			count.put(hot, 30);
			for (int i = 0; i < 40; i++) {
				long a = AreaGrid.key(r.nextInt(16) - 8, r.nextInt(16) - 8);
				if (last.containsKey(a)) continue;
				last.put(a, 100 + r.nextInt(600));
				count.put(a, 20 + r.nextInt(200));
			}
			long[] areas = last.keySet().toLongArray();
			long[] byCount = AreaOrder.heavyFirst(areas, a -> (int) count.get(a));
			long[] byTime = AreaOrder.byTime(areas, last, a -> (int) count.get(a), new Long2LongOpenHashMap());
			long t = makespan(byTime, last, 6), c = makespan(byCount, last, 6);
			assertTrue(t <= c, "семя " + seed + ": по времени " + t + ", по числу " + c);
		}
	}

	@Test
	void levelsKeepOwnTimes() {
		AreaOrder.ByLevel o = new AreaOrder.ByLevel();
		Object overworld = new Object(), nether = new Object();
		long a = far(0), b = far(1);
		long[] areas = {a, b};
		// первый тик: записей нет — по числу
		assertArrayEquals(new long[] {b, a}, o.order(overworld, areas, x -> x == b ? 5 : 1));
		o.record(overworld).putAll(times(a, 900, b, 100));
		o.record(nether).putAll(times(a, 100, b, 900));
		assertArrayEquals(new long[] {a, b}, o.order(overworld, areas, x -> x == b ? 5 : 1));
		assertArrayEquals(new long[] {b, a}, o.order(nether, areas, x -> 1));
		// карту под следующую фазу record очищает; пустая фаза — тоже
		assertEquals(0, o.record(overworld).size());
		o.idle(nether);
		assertArrayEquals(new long[] {a, b}, o.order(nether, areas, x -> 1));
		o.idle(new Object());
	}

	/**
	 * Длина фазы при раздаче как в {@code AreaPhase.pick}: свободный поток берёт первую область списка, чей замок 3×3
	 * не пересекается с замками областей в работе.
	 */
	private static long makespan(long[] order, Long2LongOpenHashMap took, int threads) {
		List<Long> pending = new ArrayList<>();
		for (long a : order) pending.add(a);
		List<long[]> running = new ArrayList<>(); // {область, конец}
		long now = 0;
		while (!pending.isEmpty() || !running.isEmpty()) {
			boolean started = true;
			while (started && running.size() < threads) {
				started = false;
				for (int i = 0; i < pending.size(); i++) {
					long a = pending.get(i);
					boolean free = true;
					for (long[] r : running) free &= !AreaGrid.conflict(a, r[0]);
					if (free) {
						pending.remove(i);
						running.add(new long[] {a, now + took.get(a)});
						started = true;
						break;
					}
				}
			}
			long next = Long.MAX_VALUE;
			for (long[] r : running) next = Math.min(next, r[1]);
			now = next;
			final long done = next;
			running.removeIf(r -> r[1] <= done);
		}
		return now;
	}
}
