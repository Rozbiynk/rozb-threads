package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.ToLongFunction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaLayoutTest {
	/** Чанк: место неизменно, сравнение — по ссылке (как у LevelChunk). */
	private static final class Chunk {
		final int x, z;

		Chunk(int x, int z) {
			this.x = x;
			this.z = z;
		}
	}

	private static ToLongFunction<Chunk> area(int size) {
		return c -> AreaGrid.ofChunk(c.x, c.z, size);
	}

	/** Прежняя раскладка через связную карту: эталон порядка областей и чанков. */
	private static Map<Long, List<List<Chunk>>> reference(List<Chunk> spawn, List<Chunk> tick, int size) {
		LinkedHashMap<Long, List<List<Chunk>>> m = new LinkedHashMap<>();
		for (Chunk c : spawn) m.computeIfAbsent(AreaGrid.ofChunk(c.x, c.z, size), k -> List.of(new ArrayList<>(), new ArrayList<>())).get(0).add(c);
		for (Chunk c : tick) m.computeIfAbsent(AreaGrid.ofChunk(c.x, c.z, size), k -> List.of(new ArrayList<>(), new ArrayList<>())).get(1).add(c);
		return m;
	}

	private static List<Chunk> grid(int from, int to) {
		List<Chunk> l = new ArrayList<>();
		for (int x = from; x < to; x++) for (int z = from; z < to; z++) l.add(new Chunk(x, z));
		return l;
	}

	@Test
	void sameAsLinkedMapLayout() {
		Random r = new Random(7);
		for (int round = 0; round < 50; round++) {
			List<Chunk> all = grid(-20, 20);
			Collections.shuffle(all, r);
			List<Chunk> spawn = new ArrayList<>(all.subList(0, r.nextInt(all.size())));
			List<Chunk> tick = new ArrayList<>(all.subList(r.nextInt(all.size()), all.size()));
			int size = 1 + r.nextInt(9);
			AreaLayout<Chunk> l = AreaLayout.build(spawn, tick, size, area(size));
			Map<Long, List<List<Chunk>>> ref = reference(spawn, tick, size);
			assertArrayEquals(ref.keySet().stream().mapToLong(Long::longValue).toArray(), l.areas());
			int k = 0;
			for (Map.Entry<Long, List<List<Chunk>>> e : ref.entrySet()) {
				assertEquals(e.getKey(), l.area(k));
				assertEquals(e.getValue().get(0), l.spawn(k));
				assertEquals(e.getValue().get(1), l.tick(k));
				assertEquals(e.getValue().get(0), l.spawnOf(e.getKey()));
				assertEquals(e.getValue().get(1), l.tickOf(e.getKey()));
				k++;
			}
		}
	}

	@Test
	void flatOffsetsSurviveRepeatedChunksAndGrowingAreaIndex() {
		Chunk a = new Chunk(-8, -8), b = new Chunk(-7, -7);
		List<Chunk> spawn = List.of(a, b, a);
		List<Chunk> tick = new ArrayList<>();
		// Новые области только во втором проходе, с несколькими расширениями массива счётчиков.
		for (int i = 0; i < 80; i++) tick.add(new Chunk(i * 8, 0));
		tick.add(b);
		tick.add(tick.get(0));
		AreaLayout<Chunk> l = AreaLayout.build(spawn, tick, 8, area(8));
		assertEquals(81, l.areaCount());
		assertEquals(spawn, l.spawn(0));
		assertEquals(List.of(b), l.tick(0));
		assertEquals(List.of(tick.get(0), tick.get(0)), l.tick(1));
		for (int k = 1; k < l.areaCount(); k++) {
			assertEquals(3, l.spawnStart(k));
			assertEquals(0, l.spawnCount(k));
			assertSame(tick.get(k - 1), l.tickAt(l.tickStart(k)));
		}
		assertEquals(tick.size(), l.tickEnd(80));
	}

	@Test
	void sameInputMeansSameObjectsInSameOrder() {
		List<Chunk> spawn = grid(0, 10), tick = grid(5, 15);
		AreaLayout<Chunk> l = AreaLayout.build(spawn, tick, 8, area(8));
		assertTrue(l.sameInput(new ArrayList<>(spawn), new ArrayList<>(tick), 8));
		// другой размер области
		assertFalse(l.sameInput(spawn, tick, 4));
		// другой порядок (ванильное перемешивание)
		List<Chunk> swapped = new ArrayList<>(spawn);
		Collections.swap(swapped, 0, 1);
		assertFalse(l.sameInput(swapped, tick, 8));
		// чанк выгружен и загружен заново: то же место, другой объект
		List<Chunk> reloaded = new ArrayList<>(tick);
		reloaded.set(3, new Chunk(tick.get(3).x, tick.get(3).z));
		assertFalse(l.sameInput(spawn, reloaded, 8));
		// чанк выпал из списка
		assertFalse(l.sameInput(spawn, tick.subList(1, tick.size()), 8));
		// списки поменялись местами
		assertFalse(l.sameInput(tick, spawn, 8));
	}

	@Test
	void inputChangeAfterBuildDoesNotLeak() {
		List<Chunk> spawn = grid(0, 4), tick = new ArrayList<>(grid(0, 4));
		AreaLayout<Chunk> l = AreaLayout.build(spawn, tick, 2, area(2));
		List<Chunk> before = List.copyOf(l.tick(0));
		tick.clear();
		// записывающий список чистится каждый тик — раскладка держит свою копию
		assertEquals(before, l.tick(0));
		assertFalse(l.sameInput(spawn, tick, 2));
		assertThrows(UnsupportedOperationException.class, () -> l.spawn(0).add(new Chunk(0, 0)));
	}

	@Test
	void areaWithoutSpawnChunksHasEmptyList() {
		Chunk a = new Chunk(0, 0), b = new Chunk(100, 100);
		AreaLayout<Chunk> l = AreaLayout.build(List.of(a), List.of(b, a), 8, area(8));
		assertEquals(2, l.areaCount());
		assertEquals(List.of(a), l.spawn(0));
		assertEquals(List.of(a), l.tick(0));
		assertTrue(l.spawn(1).isEmpty());
		assertEquals(List.of(b), l.tick(1));
		assertTrue(l.spawnOf(AreaGrid.key(5, 5)).isEmpty());
	}

	@Test
	void diffFindsChangedChunk() {
		List<Chunk> spawn = grid(0, 16), tick = grid(0, 16);
		AreaLayout<Chunk> l = AreaLayout.build(spawn, tick, 8, area(8));
		assertNull(l.diff(AreaLayout.build(new ArrayList<>(spawn), new ArrayList<>(tick), 8, area(8))));
		List<Chunk> other = new ArrayList<>(tick);
		other.set(0, new Chunk(0, 0));
		String d = l.diff(AreaLayout.build(spawn, other, 8, area(8)));
		assertTrue(d != null && d.contains("чанки блоков"), d);
		assertTrue(l.diff(AreaLayout.build(spawn, tick, 4, area(4))).startsWith("области"));
	}

	@Test
	void emptyInput() {
		AreaLayout<Chunk> l = AreaLayout.build(List.of(), List.of(), 8, area(8));
		assertEquals(0, l.areaCount());
		assertTrue(l.sameInput(List.of(), List.of(), 8));
		assertSame(List.of(), l.spawnOf(0));
	}
}
