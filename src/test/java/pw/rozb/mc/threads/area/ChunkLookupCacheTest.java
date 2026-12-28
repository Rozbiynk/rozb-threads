package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ChunkLookupCacheTest {
	@Test
	void hitMissAndNullCaching() {
		ChunkLookupCache<String> cache = new ChunkLookupCache<>();
		int s1 = ChunkLookupCache.slot(10L);
		assertEquals(ChunkLookupCache.EMPTY, cache.probeAt(s1, 10L));

		cache.putAt(s1, 10L, "chunk-10");
		assertEquals(ChunkLookupCache.HIT, cache.probeAt(s1, 10L));
		assertEquals("chunk-10", cache.valueAt(s1));
		assertEquals(1, cache.usedCount());

		int s2 = ChunkLookupCache.slot(20L);
		cache.putAt(s2, 20L, null);
		assertEquals(ChunkLookupCache.MISS_NULL, cache.probeAt(s2, 20L));
		assertNull(cache.valueAt(s2));
		assertEquals(2, cache.usedCount());
	}

	@Test
	void collisionReplacesSlotWithoutDuplicatingUsedEntry() {
		ChunkLookupCache<String> cache = new ChunkLookupCache<>();
		long k1 = 1L;
		int slot = ChunkLookupCache.slot(k1);
		long k2 = k1 + 1L;
		while (ChunkLookupCache.slot(k2) != slot) k2++;

		cache.putAt(slot, k1, "first");
		assertEquals(1, cache.usedCount());
		assertEquals(ChunkLookupCache.HIT, cache.probeAt(slot, k1));
		assertEquals(ChunkLookupCache.EMPTY, cache.probeAt(slot, k2));

		cache.putAt(slot, k2, "second");
		assertEquals(1, cache.usedCount());
		assertEquals(ChunkLookupCache.EMPTY, cache.probeAt(slot, k1));
		assertEquals(ChunkLookupCache.HIT, cache.probeAt(slot, k2));
		assertEquals("second", cache.valueAt(slot));

		cache.clear();
		assertEquals(0, cache.usedCount());
		assertEquals(ChunkLookupCache.EMPTY, cache.probeAt(slot, k2));
		assertNull(cache.valueAt(slot));
	}

	@Test
	void prepareClearsOnlyWhenRunIdChanges() {
		ChunkLookupCache<String> cache = new ChunkLookupCache<>();
		cache.prepare(1);
		int slot = ChunkLookupCache.slot(7L);
		cache.putAt(slot, 7L, "chunk-7");

		cache.prepare(1);
		assertEquals(ChunkLookupCache.HIT, cache.probeAt(slot, 7L));

		cache.prepare(2);
		assertEquals(0, cache.usedCount());
		assertEquals(ChunkLookupCache.EMPTY, cache.probeAt(slot, 7L));
		assertNull(cache.valueAt(slot));
	}
}
