package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaRangesTest {
	/** Ванильный наибольший follow_range: гаст, 100 с бонусом спавна до 11,485 %. */
	private static final double GHAST = 100 * (1 + 0.11485);
	/** Зомби на сложной: 35 с бонусом спавна и случайной добавкой до ×2,5. */
	private static final double ZOMBIE_HARD = 35 * (1 + 0.11485) * 2.5;

	@AfterEach
	void reset() {
		AreaRanges.reset();
	}

	@Test
	void followRangeFitsLock() {
		assertEquals(120.0, AreaRanges.followRangeLimit(8));
		assertEquals(56.0, AreaRanges.followRangeLimit(4));
		for (int n = 1; n <= 64; n++) {
			double limit = AreaRanges.followRangeLimit(n);
			// выборка сущностей по коробке follow от края коробки моба (до 2 блоков у гаста) читает секции ещё на 2 дальше
			if (n >= 2) assertTrue(limit + 2 + 2 <= 16 * n, "выборка в замке, область " + n);
			assertTrue(limit > 0, "область " + n);
		}
	}

	@Test
	void vanillaFollowRangeIsNotTouchedAtArea8() {
		AreaRanges.configure(8);
		assertTrue(GHAST < AreaRanges.followRange());
		assertEquals(GHAST, AreaRanges.clampFollowRange(GHAST));
		assertEquals(ZOMBIE_HARD, AreaRanges.clampFollowRange(ZOMBIE_HARD));
		assertEquals(16.0, AreaRanges.clampFollowRange(16));
		assertEquals(0.0, AreaRanges.clampFollowRange(0));
	}

	@Test
	void commandFollowRangeIsClamped() {
		AreaRanges.configure(8);
		// /attribute … follow_range base set 2048 — наибольшее, что пропускает ваниль
		assertEquals(120.0, AreaRanges.clampFollowRange(2048));
		assertEquals(120.0, AreaRanges.clampFollowRange(120.0001));
		assertEquals(120.0, AreaRanges.clampFollowRange(120));
	}

	@Test
	void spawnRangeIsClampedBothWays() {
		AreaRanges.configure(8);
		assertEquals(80, AreaRanges.spawnRange());
		assertEquals(4, AreaRanges.clampSpawnRange(4));
		assertEquals(80, AreaRanges.clampSpawnRange(80));
		assertEquals(80, AreaRanges.clampSpawnRange(32767));
		// ваниль ставит моба в (случайное − случайное) × SpawnRange: отрицательное значение — та же дальность
		assertEquals(-80, AreaRanges.clampSpawnRange(-32768));
		assertEquals(-4, AreaRanges.clampSpawnRange(-4));
		assertEquals(16, AreaRanges.spawnRangeLimit(4));
	}

	@Test
	void withoutStageNothingIsClamped() {
		assertEquals(2048.0, AreaRanges.clampFollowRange(2048));
		assertEquals(32767, AreaRanges.clampSpawnRange(32767));
		AreaRanges.configure(8);
		AreaRanges.off();
		assertEquals(2048.0, AreaRanges.clampFollowRange(2048));
		assertEquals(-32768, AreaRanges.clampSpawnRange(-32768));
	}

	@Test
	void logOncePerType() {
		assertTrue(AreaRanges.firstTime("follow_range minecraft:zombie"));
		assertFalse(AreaRanges.firstTime("follow_range minecraft:zombie"));
		assertTrue(AreaRanges.firstTime("follow_range minecraft:ghast"));
		// строки пишутся тем же ключом: после первой по типу — молчат
		AreaRanges.followRangeClamped("minecraft:husk", 300, 120);
		assertFalse(AreaRanges.firstTime("follow_range minecraft:husk"));
		AreaRanges.spawnRangeClamped("MinecartSpawner", 500, 80);
		assertFalse(AreaRanges.firstTime("SpawnRange MinecartSpawner"));
		assertTrue(AreaRanges.firstTime("SpawnRange SpawnerBlockEntity"));
	}
}
