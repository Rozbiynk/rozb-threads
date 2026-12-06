package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class AreaChunkMemoTest {
	/** Как {@code ChunkPos.pack}: x в младших 32 битах, z в старших. */
	private static long pack(int x, int z) {
		return (x & 0xFFFFFFFFL) | ((z & 0xFFFFFFFFL) << 32);
	}

	@Test
	void ownLockOfEightChunkAreaHasNoCollisions() {
		// замок 3×3 области 8 чанков — 24×24 чанка, в том числе у отрицательных координат
		for (int ax : new int[] {0, -8, 800, -1608}) {
			Set<Integer> slots = new HashSet<>();
			for (int x = ax - 8; x < ax + 16; x++) for (int z = ax - 8; z < ax + 16; z++) slots.add(AreaChunkMemo.slot(pack(x, z)));
			assertEquals(24 * 24, slots.size(), "область у " + ax);
		}
	}

	@Test
	void hitMissAndCounters() {
		AreaChunkMemo m = new AreaChunkMemo();
		Object a = "a", b = "b";
		assertNull(m.get(pack(1, 2)));
		m.put(pack(1, 2), a);
		m.put(pack(-3, 7), b);
		assertSame(a, m.get(pack(1, 2)));
		assertSame(b, m.get(pack(-3, 7)));
		assertSame(a, m.get(pack(1, 2)));
		assertNull(m.get(pack(2, 1)));
		assertEquals(3, m.takeHits());
		assertEquals(2, m.takeMisses());
		assertEquals(0, m.takeHits());
		assertEquals(0, m.takeMisses());
	}

	@Test
	void collisionOverwritesAndKeyIsChecked() {
		AreaChunkMemo m = new AreaChunkMemo();
		long k1 = pack(5, 5), k2 = pack(5 + 64, 5 - 128);
		assertEquals(AreaChunkMemo.slot(k1), AreaChunkMemo.slot(k2));
		m.put(k1, "1");
		assertNull(m.get(k2), "в ячейке другой ключ — промах, не чужой чанк");
		m.put(k2, "2");
		assertNull(m.get(k1));
		assertSame("2", m.get(k2));
		assertEquals(1, m.size(), "перезапись ячейки не занимает новую");
	}

	@Test
	void absentMarkerIsStoredAndCleared() {
		AreaChunkMemo m = new AreaChunkMemo();
		long k = pack(-12, 34);
		m.put(k, AreaChunkMemo.ABSENT);
		assertSame(AreaChunkMemo.ABSENT, m.get(k));
		assertEquals(1, m.size());
		m.clear();
		assertNull(m.get(k));
		assertEquals(0, m.size());
	}

	@Test
	void clearEmptiesOnlyUsedSlotsAndNullIsNotStored() {
		AreaChunkMemo m = new AreaChunkMemo();
		m.put(pack(0, 0), null);
		assertEquals(0, m.size());
		assertEquals(0, m.takeMisses());
		for (int x = 0; x < 64; x++) for (int z = 0; z < 64; z++) m.put(pack(x, z), x + ":" + z);
		assertEquals(AreaChunkMemo.SIZE, m.size());
		m.clear();
		assertEquals(0, m.size());
		for (int x = 0; x < 64; x++) for (int z = 0; z < 64; z++) assertNull(m.get(pack(x, z)));
		// после стирания список занятых снова с нуля: заполнение заново не выходит за массив
		for (int round = 0; round < 3; round++) {
			for (int x = -80; x < 80; x++) for (int z = -80; z < 80; z++) m.put(pack(x, z), "x");
			assertEquals(AreaChunkMemo.SIZE, m.size());
			m.clear();
		}
	}
}
