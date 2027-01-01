package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.debugreport.DebugText;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaEntityProfileTest {
	@Test
	void workerAccGrowsDrainsAndResets() {
		AreaEntityProfile.WorkerAcc w1 = new AreaEntityProfile.WorkerAcc();
		AreaEntityProfile.WorkerAcc w2 = new AreaEntityProfile.WorkerAcc();
		w1.record(-1, 500_000L);
		w1.record(10, -200L);
		w1.record(10, 2_000_000L);
		w2.record(10, 3_000_000L);
		w2.record(400, 5_000_000L);

		AreaEntityProfile total = new AreaEntityProfile();
		total.drain(w1);
		total.drain(w2);

		assertEquals(4L, total.totalCount());
		assertEquals(10_000_000L, total.totalNanos());

		// повторный слив не должен дублировать значения
		total.drain(w1);
		total.drain(w2);
		assertEquals(4L, total.totalCount());
		assertEquals(10_000_000L, total.totalNanos());

		total.reset();
		assertEquals(0L, total.totalCount());
		assertEquals(0L, total.totalNanos());
	}

	@Test
	void shortNameStripsMinecraftPrefix() {
		assertEquals("villager", AreaEntityProfile.shortName("minecraft:villager"));
		assertEquals("mod:boss", AreaEntityProfile.shortName("mod:boss"));
		assertEquals("?", AreaEntityProfile.shortName(""));
		assertEquals("?", AreaEntityProfile.shortName(null));
	}

	@Test
	void reportLineSortsByNanosAndRollsUpRest() {
		AreaEntityProfile p = new AreaEntityProfile();
		p.record(1, 1_000_000L);
		p.record(2, 5_000_000L);
		p.record(3, 2_000_000L);
		p.record(4, 2_000_000L);
		Map<Integer, String> names = Map.of(1, "item", 2, "villager", 3, "zombie", 4, "skeleton");

		String line = p.reportLine(10, 160, id -> names.getOrDefault(id, "#" + id), 2);
		assertNotNull(line);
		assertTrue(line.contains("1/16 тиков, 160 тиков сервера"));
		assertTrue(line.contains("всего 0.4/тик, 1.00 cpu-мс/тик"));
		// при равных наносекундах (zombie id=3 и skeleton id=4) сначала идёт меньший id — zombie
		assertTrue(line.indexOf("villager") < line.indexOf("zombie"));
		assertTrue(line.contains("villager 0.1 / 0.50 мс (50%)"));
		assertTrue(line.contains("zombie 0.1 / 0.20 мс (20%)"));
		assertTrue(line.contains("прочее (типов: 2) 0.2 / 0.30 мс (30%)"));

		assertNull(p.reportLine(0, 0, id -> "x", 2));
		p.reset();
		assertNull(p.reportLine(10, 160, id -> "x", 2));
	}

	@Test
	void debugAreasLineRespectsMaxLenWithoutMidEntryCut() {
		AreaEntityProfile p = new AreaEntityProfile();
		for (int i = 0; i < 15; i++) {
			p.record(i, (15L - i) * 1_000_000L);
		}
		String line = p.debugAreasLine(10, id -> "very_long_entity_type_name_" + id, 140);
		assertNotNull(line);
		assertTrue(line.length() <= 140);
		assertTrue(line.startsWith("areas ("));
		assertTrue(line.endsWith("%)"));
		assertTrue(line.contains("very_long_entity_type_name_0"));

		String full = p.debugAreasLine(10, id -> "e" + id, DebugText.MAX_MSG);
		assertNotNull(full);
		assertTrue(full.length() <= DebugText.MAX_MSG);
		assertTrue(full.contains("e0") && full.contains("e9"));
		assertTrue(!full.contains("e10"));
	}

	@Test
	void debugMainLineIncludesAllKindsAndMergeFrom() {
		MainReasons a = new MainReasons();
		a.slot(MainReasons.Kind.CLASS, "игрок", "ServerPlayer", null).add(3_000_000L);
		a.slot(MainReasons.Kind.BORDER, "ItemEntity").add(1_000_000L);
		MainReasons b = new MainReasons();
		b.slot(MainReasons.Kind.FAST, "Villager").add(2_000_000L);
		b.slot(MainReasons.Kind.PLAYER_VEHICLE, "Boat").add(4_000_000L);
		b.slot(MainReasons.Kind.CLASS, "игрок", "ServerPlayer", null).add(2_000_000L);

		MainReasons merged = new MainReasons();
		merged.mergeFrom(a);
		merged.mergeFrom(b);
		assertEquals(5L, merged.count());

		// исходный a не должен измениться
		assertEquals(2L, a.count());

		String line = AreaEntityProfile.debugMainLine(merged, 10, DebugText.MAX_MSG);
		assertNotNull(line);
		assertTrue(line.startsWith("main (1.2 мс/тик, 0.5 шт): ") || line.startsWith("main (1.2 мс/тик, 1 шт): "));
		assertTrue(line.contains("игрок ServerPlayer"));
		assertTrue(line.contains("транспорт игрока Boat"));
		assertTrue(line.contains("быстрая Villager"));
		assertTrue(line.contains("у границы области ItemEntity"));
		assertTrue(line.length() <= DebugText.MAX_MSG);
		assertTrue(line.endsWith("%)"));
	}

	@Test
	void areaPhaseDrainsFromMultipleWorkers() throws Exception {
		AreaEntityProfile total = new AreaEntityProfile();
		try (AreaPhase phase = new AreaPhase(2, "rozb-threads-test-ep-")) {
			long[] areas = {AreaGrid.key(0, 0), AreaGrid.key(10, 10), AreaGrid.key(20, 20), AreaGrid.key(30, 30)};
			AreaPhase.Result res = phase.run(areas, a -> {
				AreaPhase.Worker w = AreaPhase.currentWorker();
				w.entityAcc().record(5, 100_000L);
				w.entityAcc().record(300, 200_000L);
			}, reqs -> {
			}, 5_000_000_000L);
			assertEquals(AreaPhase.Outcome.DONE, res.outcome());
			phase.drainEntityProfile(total);
		}
		assertEquals(8L, total.totalCount());
		assertEquals(1_200_000L, total.totalNanos());
	}
}
