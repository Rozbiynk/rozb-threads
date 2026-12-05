package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaGlobalCapTest {
	@Test
	void limitMatchesVanillaFormula() {
		assertEquals(70, AreaGlobalCap.limit(70, 289));
		assertEquals(140, AreaGlobalCap.limit(70, 578));
		assertEquals(0, AreaGlobalCap.limit(70, 0));
		assertEquals(0, AreaGlobalCap.limit(0, 289));
	}

	@Test
	void canSpawnAccountsForAddedSinceRecount() {
		// лимит 70 при 289 чанках
		assertTrue(AreaGlobalCap.canSpawn(69, 0, 70, 289));
		assertFalse(AreaGlobalCap.canSpawn(70, 0, 70, 289));
		assertFalse(AreaGlobalCap.canSpawn(68, 2, 70, 289));
		assertTrue(AreaGlobalCap.canSpawn(68, 1, 70, 289));
	}

	@Test
	void filterDropsExhaustedAndKeepsOriginalListWhenUnchanged() {
		List<String> cats = List.of("monster", "creature", "ambient");
		Map<String, Integer> ord = Map.of("monster", 0, "creature", 1, "ambient", 2);
		Map<String, Integer> count = Map.of("monster", 68, "creature", 9, "ambient", 10);
		Map<String, Integer> cap = Map.of("monster", 70, "creature", 10, "ambient", 15);
		int[] zero = {0, 0, 0};
		assertSame(cats, AreaGlobalCap.filter(cats, ord::get, count::get, zero, cap::get, 289));
		int[] added = {3, 1, 2};
		assertEquals(List.of("ambient"), AreaGlobalCap.filter(cats, ord::get, count::get, added, cap::get, 289));
		int[] full = {5, 5, 5};
		assertEquals(List.of(), AreaGlobalCap.filter(cats, ord::get, count::get, full, cap::get, 289));
	}
}
