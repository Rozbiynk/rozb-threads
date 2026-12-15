package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.area.AreaNavigationGuard.RecomputeAction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaNavigationGuardTest {
	@Test
	void recomputeActionClassifiesCenterNeighborsAndOutsideForSize8() {
		long area = AreaGrid.key(0, 0);
		int size = 8;

		// Центральная область 1×1: чанки [0..7] × [0..7]
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(area, 0, 0, size));
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(area, 7, 7, size));
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(area, 0, 7, size));
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(area, 7, 0, size));

		// Все 8 соседних областей в замке 3×3: [-8..-1] и [8..15]
		int[] neighborBands = {-8, -1, 8, 15};
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx == 0 && dz == 0) continue;
				for (int bx : dx == -1 ? new int[]{-8, -1} : dx == 0 ? new int[]{0, 7} : new int[]{8, 15}) {
					for (int bz : dz == -1 ? new int[]{-8, -1} : dz == 0 ? new int[]{0, 7} : new int[]{8, 15}) {
						assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(area, bx, bz, size),
							"ожидался DEFER для соседа (" + bx + "," + bz + ")");
					}
				}
			}
		}
		assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(area, neighborBands[0], 0, size));

		// Сразу за границей замка 3×3: -9 и 16
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area, -9, 0, size));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area, 0, -9, size));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area, 16, 0, size));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area, 0, 16, size));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area, -9, -9, size));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area, 16, 16, size));
	}

	@Test
	void recomputeActionHandlesNegativeAreasAndSize4() {
		long areaNeg = AreaGrid.key(-1, -1);
		// При size = 8 область (-1,-1) занимает [-8..-1] × [-8..-1], замок 3×3 — [-16..7] × [-16..7]
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(areaNeg, -8, -8, 8));
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(areaNeg, -1, -1, 8));
		assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(areaNeg, -16, -8, 8));
		assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(areaNeg, -9, -1, 8));
		assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(areaNeg, 0, 7, 8));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(areaNeg, -17, -1, 8));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(areaNeg, 8, 0, 8));

		// Размер области size = 4: центр (0,0) -> [0..3], замок 3×3 -> [-4..7]
		long area0 = AreaGrid.key(0, 0);
		assertEquals(RecomputeAction.RUN_NOW, AreaNavigationGuard.recomputeAction(area0, 3, 3, 4));
		assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(area0, -4, 0, 4));
		assertEquals(RecomputeAction.DEFER, AreaNavigationGuard.recomputeAction(area0, 7, -1, 4));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area0, -5, 0, 4));
		assertEquals(RecomputeAction.SKIP, AreaNavigationGuard.recomputeAction(area0, 8, 3, 4));
	}

	@Test
	void canReadGroundYRespects3x3ChunkLockBoundaries() {
		long area = AreaGrid.key(0, 0);
		int size = 8;
		// Замок 3×3 покрывает чанки [-8..15], то есть блоки [-128..255] (координаты [-128.0, 256.0))
		assertTrue(AreaNavigationGuard.canReadGroundY(area, -128.0, -128.0, size));
		assertTrue(AreaNavigationGuard.canReadGroundY(area, 0.5, -0.01, size));
		assertTrue(AreaNavigationGuard.canReadGroundY(area, 255.999, 255.999, size));
		assertTrue(AreaNavigationGuard.canReadGroundY(area, -128.0, 255.99, size));

		// Сразу за границей замка 3×3
		assertFalse(AreaNavigationGuard.canReadGroundY(area, -128.001, 0.0, size));
		assertFalse(AreaNavigationGuard.canReadGroundY(area, 0.0, -128.001, size));
		assertFalse(AreaNavigationGuard.canReadGroundY(area, 256.0, 0.0, size));
		assertFalse(AreaNavigationGuard.canReadGroundY(area, 0.0, 256.0, size));

		// Неконечные координаты безопасны
		assertFalse(AreaNavigationGuard.canReadGroundY(area, Double.NaN, 0.0, size));
		assertFalse(AreaNavigationGuard.canReadGroundY(area, 0.0, Double.POSITIVE_INFINITY, size));
		assertFalse(AreaNavigationGuard.canReadGroundY(area, Double.NEGATIVE_INFINITY, 0.0, size));
	}
}
