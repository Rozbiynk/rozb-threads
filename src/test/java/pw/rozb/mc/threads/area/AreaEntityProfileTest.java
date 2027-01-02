package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.debugreport.DebugText;

import java.util.ArrayList;
import java.util.List;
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
	void mergeFromAccumulatesWithoutClearingSource() {
		AreaEntityProfile dst = new AreaEntityProfile();
		dst.record(1, 1_000_000L);
		dst.record(2, 2_000_000L);
		AreaEntityProfile src = new AreaEntityProfile();
		src.record(2, 3_000_000L);
		src.record(7, 4_000_000L);

		dst.mergeFrom(src);
		dst.mergeFrom(null);

		assertEquals(4L, dst.totalCount());
		assertEquals(10_000_000L, dst.totalNanos());
		// источник не очищен и не изменён
		assertEquals(2L, src.totalCount());
		assertEquals(7_000_000L, src.totalNanos());
		// повторный слив удваивает вклад источника
		dst.mergeFrom(src);
		assertEquals(6L, dst.totalCount());
		assertEquals(17_000_000L, dst.totalNanos());
	}

	@Test
	void debugAccumulatorThrottlesByWallClockAndMergesSprintWindows() {
		AreaEntityProfile.DebugAccumulator acc = new AreaEntityProfile.DebugAccumulator();
		List<String> out = new ArrayList<>();
		java.util.function.Consumer<String> sink = out::add;
		java.util.function.IntFunction<String> nameOf = id -> "e" + id;
		acc.markStartIfUnset(1_000_000L);
		// 5 окон по 1200 тиков сервера (75 замеров) в пределах двух минут — отправки нет
		for (int i = 0; i < 5; i++) {
			acc.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_000_000L + i * 30_000L, 300_000L, nameOf,
				DebugText.MAX_MSG, sink);
		}
		assertEquals(0, out.size(), out.toString());
		// шестое окно через 5 минут — две сводки по объединённым средним
		acc.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_300_000L, 300_000L, nameOf, DebugText.MAX_MSG, sink);
		assertEquals(2, out.size(), out.toString());
		assertTrue(out.get(0).startsWith("areas ("), out.get(0));
		assertTrue(out.get(1).startsWith("main ("), out.get(1));
		assertTrue(out.get(0).contains("1.0 cpu-мс/тик, 1 шт"), out.get(0));
		assertTrue(out.get(1).contains("1.0 мс/тик, 1 шт"), out.get(1));
		// накопитель сброшен: следующее окно через 10 с отправку не даёт
		out.clear();
		acc.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_310_000L, 300_000L, nameOf, DebugText.MAX_MSG, sink);
		assertEquals(0, out.size(), out.toString());

		// откат часов: windowStartMs сбрасывается на nowMs, преждевременно не отправляем
		AreaEntityProfile.DebugAccumulator rolled = new AreaEntityProfile.DebugAccumulator();
		List<String> out2 = new ArrayList<>();
		rolled.markStartIfUnset(1_000_000L);
		rolled.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_200_000L, 300_000L, nameOf, DebugText.MAX_MSG,
			out2::add);
		assertEquals(0, out2.size(), out2.toString());
		rolled.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 900_000L, 300_000L, nameOf, DebugText.MAX_MSG,
			out2::add);
		assertEquals(0, out2.size(), out2.toString());
		rolled.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_200_000L, 300_000L, nameOf, DebugText.MAX_MSG,
			out2::add);
		assertEquals(2, out2.size(), out2.toString());

		// нижняя граница minPeriod: при periodMillis 10 с всё равно ждём не меньше 60 с
		AreaEntityProfile.DebugAccumulator floored = new AreaEntityProfile.DebugAccumulator();
		List<String> out3 = new ArrayList<>();
		floored.markStartIfUnset(1_000_000L);
		floored.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_010_000L, 10_000L, nameOf, DebugText.MAX_MSG,
			out3::add);
		assertEquals(0, out3.size(), out3.toString());
		floored.accumulateAndMaybeEmit(windowAreas(), windowMain(), 75L, 1200L, 1_060_000L, 10_000L, nameOf, DebugText.MAX_MSG,
			out3::add);
		assertEquals(2, out3.size(), out3.toString());
	}

	private static AreaEntityProfile windowAreas() {
		AreaEntityProfile p = new AreaEntityProfile();
		for (int i = 0; i < 75; i++) p.record(1, 1_000_000L);
		return p;
	}

	private static MainReasons windowMain() {
		MainReasons m = new MainReasons();
		for (int i = 0; i < 1200; i++) m.slot(MainReasons.Kind.CLASS, "игрок", "ServerPlayer", null).add(1_000_000L);
		return m;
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
