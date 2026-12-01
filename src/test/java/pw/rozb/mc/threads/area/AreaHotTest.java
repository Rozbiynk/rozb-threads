package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaHotTest {
	private static Long2LongOpenHashMap times(long... pairs) {
		Long2LongOpenHashMap m = new Long2LongOpenHashMap();
		for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
		return m;
	}

	@Test
	void baseWithVillagersIsHot() {
		AreaHot h = new AreaHot();
		// «фермы»: одна область 12,6 мс, двадцать по 0,4 мс, шесть потоков: порог (12,6 + 8) / 6 ≈ 3,4 мс
		Long2LongOpenHashMap t = times(1, 12_600_000);
		for (long a = 2; a < 22; a++) t.put(a, 400_000);
		h.update(t, 6);
		assertTrue(h.contains(1));
		assertFalse(h.contains(2));
		assertEquals(1, h.size());
	}

	@Test
	void evenLoadHasNoHotArea() {
		AreaHot h = new AreaHot();
		Long2LongOpenHashMap t = new Long2LongOpenHashMap();
		for (long a = 0; a < 30; a++) t.put(a, 1_000_000);
		h.update(t, 6);
		assertEquals(0, h.size());
	}

	@Test
	void hysteresisKeepsHotJustBelowThreshold() {
		AreaHot h = new AreaHot();
		h.update(times(1, 10, 2, 2, 3, 2, 4, 2), 2); // порог 8: область 1 горячая
		assertTrue(h.contains(1));
		h.update(times(1, 7, 2, 3, 3, 3, 4, 3), 2); // порог 8, 7 > 0,8 × 8 — остаётся
		assertTrue(h.contains(1));
		h.update(times(1, 6, 2, 4, 3, 4, 4, 4), 2); // порог 9, 6 < 7,2 — уходит
		assertFalse(h.contains(1));
		h.update(times(1, 7, 2, 3, 3, 3, 4, 3), 2); // не была горячей: 7 < 8 — не становится
		assertFalse(h.contains(1));
	}

	@Test
	void emptyOrIdleClearsHot() {
		AreaHot h = new AreaHot();
		h.update(times(1, 100, 2, 1), 4);
		assertTrue(h.contains(1));
		h.update(new Long2LongOpenHashMap(), 4);
		assertEquals(0, h.size());
		h.update(times(1, 100), 0);
		assertEquals(0, h.size());
	}

	@Test
	void levelsDoNotShareHotAreas() {
		AreaHot.ByLevel h = new AreaHot.ByLevel();
		Object overworld = new Object(), nether = new Object();
		h.times(overworld).putAll(times(1, 100, 2, 1));
		h.update(overworld, 4);
		// та же область 1 в аду — лёгкая, горячая там область 5
		h.times(nether).putAll(times(1, 1, 5, 100));
		h.update(nether, 4);
		assertTrue(h.contains(overworld, 1));
		assertFalse(h.contains(overworld, 5));
		assertTrue(h.contains(nether, 5));
		assertFalse(h.contains(nether, 1));
		// мир без фаз — без горячих
		assertFalse(h.contains(new Object(), 1));
	}

	@Test
	void idlePhaseClearsOnlyItsLevel() {
		AreaHot.ByLevel h = new AreaHot.ByLevel();
		Object overworld = new Object(), nether = new Object();
		h.times(overworld).putAll(times(1, 100, 2, 1));
		h.update(overworld, 4);
		h.times(nether).putAll(times(5, 100, 6, 1));
		h.update(nether, 4);
		h.idle(nether);
		assertEquals(0, h.size(nether));
		assertTrue(h.contains(overworld, 1));
		// пустая фаза снимает и гистерезис: после неё область становится горячей только заново выше порога
		h.times(nether).putAll(times(5, 7, 6, 3, 7, 3, 8, 3));
		h.update(nether, 2);
		assertFalse(h.contains(nether, 5));
		// у мира, где фаз ещё не было, пустая фаза ничего не заводит
		h.idle(new Object());
	}

	@Test
	void timesAreClearedForNextPhase() {
		AreaHot.ByLevel h = new AreaHot.ByLevel();
		Object level = new Object();
		h.times(level).putAll(times(1, 100, 2, 1));
		h.update(level, 4);
		assertTrue(h.contains(level, 1));
		// следующая фаза: в карте только её области
		Long2LongOpenHashMap t = h.times(level);
		assertEquals(0, t.size());
		t.put(2, 100);
		t.put(3, 1);
		h.update(level, 4);
		assertFalse(h.contains(level, 1));
		assertTrue(h.contains(level, 2));
	}
}
