package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaHandlersTest {
	@Test
	void directOnlyForOwnFabricApiAndMarked() {
		Set<String> api = Set.of("fabric-api", "fabric-lifecycle-events-v1", "fabric-api-base");
		List<String> marked = List.of("rozb_core");
		assertTrue(AreaHandlers.direct("rozb_threads", api, marked));
		assertTrue(AreaHandlers.direct("fabricloader", api, marked));
		assertTrue(AreaHandlers.direct("fabric-lifecycle-events-v1", api, marked));
		assertTrue(AreaHandlers.direct("rozb_core", api, marked));
		// чужой мод с «fabric-» в имени — не Fabric API, под замком
		assertFalse(AreaHandlers.direct("fabric-language-kotlin", api, marked));
		assertFalse(AreaHandlers.direct("lithium", api, marked));
		// не нашли, чей класс, — под замком
		assertFalse(AreaHandlers.direct("", api, marked));
	}

	@Test
	void unknownMarkedAreListed() {
		Set<String> loaded = Set.of("lithium", "rozb_core");
		assertEquals(List.of("ledgr", "rozb_shop"),
			AreaHandlers.unknownMarked(List.of("lithium", "ledgr", "rozb_core", "rozb_shop"), loaded::contains));
		assertTrue(AreaHandlers.unknownMarked(List.of(), loaded::contains).isEmpty());
	}

	@Test
	void lineSortsByHeldTime() {
		assertEquals("Слушатели событий Fabric API: под общим замком 3, напрямую 40; вызовы под замком из потоков областей "
			+ "с запуска: не было", AreaHandlers.line(3, 40, Map.of()));
		Map<String, long[]> m = new LinkedHashMap<>();
		m.put("ledger", new long[] {10, 2_000_000, 100_000});
		m.put("clans", new long[] {500, 12_340_000, 1_500_000});
		m.put("", new long[] {1, 50_000, 0});
		String l = AreaHandlers.line(5, 7, m);
		assertTrue(l.endsWith("clans 500 / 12.3 мс (ожидание 1.5 мс), ledger 10 / 2.0 мс (ожидание 0.1 мс), (мод не найден) 1 / "
			+ "0.1 мс (ожидание 0.0 мс)"), l);
		for (int i = 0; i < 7; i++) m.put("mod" + i, new long[] {1, 1, 0});
		assertTrue(AreaHandlers.line(0, 0, m).endsWith(" и ещё " + (m.size() - AreaHandlers.LINE_MODS)));
	}

	@Test
	void countedCallsShowUp() {
		AreaHandlers.count("testmod-counted", 1_000_000, 3_000_000);
		AreaHandlers.count("testmod-counted", 0, 1_000_000);
		assertTrue(AreaHandlers.line().contains("testmod-counted 2 / 4.0 мс (ожидание 1.0 мс)"), AreaHandlers.line());
	}
}
