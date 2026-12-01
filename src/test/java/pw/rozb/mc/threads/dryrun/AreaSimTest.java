package pw.rozb.mc.threads.dryrun;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaSimTest {
	private static final int E = DryRunCategory.ENTITY.ordinal();
	private static final int ALL = -1;

	/** Области размера 1 (чанк = область) с работой сущностей. */
	private static AreaSim.Areas areas(int[][] xzCost) {
		ChunkCostCodec.Builder b = new ChunkCostCodec.Builder();
		for (int[] a : xzCost) b.add(a[0], a[1], E, a[2]);
		return AreaSim.build(b.build(), 1);
	}

	private static long span(AreaSim.Areas a, int threads) {
		long[] c = a.costs(ALL);
		return AreaSim.makespan(a, c, AreaSim.order(a, c), threads);
	}

	private static long span(AreaSim.Areas a, int threads, int r) {
		long[] c = a.costs(ALL);
		return AreaSim.makespan(a, c, AreaSim.order(a, c), threads, r);
	}

	/** Углы квадрата 5×5 и область сразу за его краем. */
	private static AreaSim.Areas corners() {
		return areas(new int[][]{{0, 0, 10}, {4, 4, 20}, {4, 0, 30}, {0, 4, 40}, {5, 0, 7}});
	}

	@Test
	void conflictIsWithinTwoOnBothAxes() {
		assertTrue(AreaSim.conflict(0, 0, 2, 2));
		assertTrue(AreaSim.conflict(0, 0, -2, 1));
		assertFalse(AreaSim.conflict(0, 0, 3, 0));
		assertFalse(AreaSim.conflict(0, 0, 0, -3));
		assertFalse(AreaSim.conflict(0, 0, 3, 3));
		// замок 5×5 (радиус 2): конфликт до разницы 4
		assertTrue(AreaSim.conflict(0, 0, 4, -4, 2));
		assertFalse(AreaSim.conflict(0, 0, 5, 0, 2));
		assertEquals("8", AreaSim.label(2));
		assertEquals("4r2", AreaSim.label(4));
		// запас замка, блоков: 16 × размер × радиус — для каждого варианта сетки по порядку
		int[] reach = {32, 64, 128, 256, 128, 128, 64};
		assertEquals(reach.length, AreaSim.SIZES.length);
		for (int i = 0; i < reach.length; i++) assertEquals(reach[i], AreaSim.reach(i), AreaSim.label(i));
		assertEquals("2r4", AreaSim.label(5));
	}

	@Test
	void buildSumsChunksIntoAreas() {
		ChunkCostCodec.Builder b = new ChunkCostCodec.Builder();
		b.add(0, 0, E, 1);
		b.add(7, 7, DryRunCategory.CHUNK.ordinal(), 2);
		b.add(8, 0, E, 4); // уже область (1, 0)
		b.add(-1, 0, E, 8); // область (-1, 0): floorDiv
		AreaSim.Areas a = AreaSim.build(b.build(), 8);
		assertEquals(3, a.n);
		int i0 = a.find(0, 0), i1 = a.find(1, 0), im = a.find(-1, 0);
		assertEquals(3, a.costs(ALL)[i0]);
		assertEquals(1, a.costs(1 << E)[i0]);
		assertEquals(4, a.costs(ALL)[i1]);
		assertEquals(8, a.costs(ALL)[im]);
		assertEquals(-1, a.find(5, 5));
	}

	@Test
	void farAreasRunInParallel() {
		AreaSim.Areas a = areas(new int[][]{{0, 0, 10}, {3, 0, 10}, {0, 3, 10}, {3, 3, 10}});
		assertEquals(40, span(a, 1));
		assertEquals(20, span(a, 2));
		assertEquals(10, span(a, 4));
		assertEquals(10, span(a, 6));
	}

	@Test
	void neighboursDoNotParallelise() {
		// все в одном окне 3×3 — попарно конфликтуют
		AreaSim.Areas a = areas(new int[][]{{0, 0, 10}, {1, 0, 10}, {2, 2, 10}, {0, 2, 10}});
		assertEquals(40, span(a, 4));
		long[] c = a.costs(ALL);
		assertEquals(40, AreaSim.maxWindow(a, c));
		AreaSim.Groups g = AreaSim.groups(a, c);
		assertEquals(4, g.largest().count());
		assertEquals(1, g.groups());
	}

	@Test
	void chainRunsEndsTogetherAndMiddleAfter() {
		// 0 — 2 — 4: соседние конфликтуют, крайние нет
		AreaSim.Areas a = areas(new int[][]{{0, 0, 10}, {2, 0, 10}, {4, 0, 10}});
		assertEquals(20, span(a, 2));
		assertEquals(20, span(a, 3));
		long[] c = a.costs(ALL);
		assertEquals(20, AreaSim.maxWindow(a, c));
		AreaSim.Groups g = AreaSim.groups(a, c);
		assertEquals(3, g.largest().count());
		assertEquals(30, g.costliest().cost());
	}

	@Test
	void greedyTakesMostExpensiveFirstAndWaits() {
		// дорогая область (0,0) блокирует соседку (1,0); далёкая (10,0) идёт рядом
		AreaSim.Areas a = areas(new int[][]{{0, 0, 100}, {1, 0, 5}, {10, 0, 30}});
		// 2 потока: t=0 [0,0]=100 и [10,0]=30; (1,0) ждёт конца (0,0) → 105
		assertEquals(105, span(a, 2));
		long[] c = a.costs(ALL);
		int[] ord = AreaSim.order(a, c);
		assertEquals(a.find(0, 0), ord[0]);
		assertEquals(a.find(1, 0), ord[2]);
	}

	@Test
	void zeroCostAreasAreIgnored() {
		ChunkCostCodec.Builder b = new ChunkCostCodec.Builder();
		b.add(0, 0, DryRunCategory.BLOCK_ENTITY.ordinal(), 50);
		b.add(5, 0, E, 7);
		AreaSim.Areas a = AreaSim.build(b.build(), 1);
		long[] onlyEntities = a.costs(1 << E);
		int[] ord = AreaSim.order(a, onlyEntities);
		assertEquals(1, ord.length);
		assertEquals(7, AreaSim.makespan(a, onlyEntities, ord, 4));
		assertEquals(0, AreaSim.makespan(a, new long[a.n], AreaSim.order(a, new long[a.n]), 4));
		assertEquals(1, AreaSim.groups(a, onlyEntities).groups());
	}

	@Test
	void maxWindowOnSparseGrid() {
		AreaSim.Areas a = areas(new int[][]{{-100, 50, 3}, {-99, 52, 4}, {-98, 51, 5}, {-97, 51, 100}, {200, 200, 50}});
		long[] c = a.costs(ALL);
		// окно x -99..-97, z 50..52: 4 + 5 + 100
		assertEquals(109, AreaSim.maxWindow(a, c));
	}

	@Test
	void window5x5AtRadius2() {
		AreaSim.Areas a = corners();
		long[] c = a.costs(ALL);
		// замок 3×3: углы друг другу не мешают (разница 4), окно 3×3 — самый дорогой угол (0,4)
		assertEquals(40, AreaSim.maxWindow(a, c, 1));
		// замок 5×5: окно x 0…4, z 0…4 — все четыре угла; (5,0) в окно x 1…5 с (4,0) и (4,4): 57
		assertEquals(100, AreaSim.maxWindow(a, c, 2));
		// замок 9×9: окно накрывает всё
		assertEquals(107, AreaSim.maxWindow(a, c, 4));
	}

	@Test
	void makespanWithWiderLock() {
		AreaSim.Areas a = corners();
		// r = 1, 4 потока: углы сразу все четыре; (5,0) ждёт (4,0) до 30 и кончает в 37; фаза — по (0,4): 40
		assertEquals(40, span(a, 4, 1));
		// r = 2: углы попарно конфликтуют и идут друг за другом 40 + 30 + 20 + 10; (5,0) (до (0,4) 5 по x) — рядом
		// с первым: 0…7
		assertEquals(100, span(a, 4, 2));
		// r = 4: конфликтуют все пять — подряд
		assertEquals(107, span(a, 4, 4));
	}

	@Test
	void groupsWithWiderLock() {
		AreaSim.Areas a = corners();
		long[] c = a.costs(ALL);
		AreaSim.Groups g1 = AreaSim.groups(a, c, 1);
		// r = 1: связаны только (4,0) и (5,0); остальные поодиночке
		assertEquals(4, g1.groups());
		assertEquals(new AreaSim.Group(2, 37), g1.largest());
		assertEquals(new AreaSim.Group(1, 40), g1.costliest());
		AreaSim.Groups g2 = AreaSim.groups(a, c, 2);
		assertEquals(1, g2.groups());
		assertEquals(new AreaSim.Group(5, 107), g2.largest());
	}

	@Test
	void chainStep4AtRadius2And4() {
		// 0 — 4 — 8 — 12 по x: при r = 2 конфликтуют только соседи (разница 4), при r = 4 — до разницы 8
		AreaSim.Areas a = areas(new int[][]{{0, 0, 10}, {4, 0, 10}, {8, 0, 10}, {12, 0, 10}});
		long[] c = a.costs(ALL);
		// r = 2: окно 5 областей — два звена; 2 потока: (0) и (8), потом (4) и (12)
		assertEquals(20, AreaSim.maxWindow(a, c, 2));
		assertEquals(20, span(a, 2, 2));
		assertEquals(40, span(a, 1, 2));
		AreaSim.Groups g2 = AreaSim.groups(a, c, 2);
		assertEquals(1, g2.groups());
		assertEquals(new AreaSim.Group(4, 40), g2.largest());
		// r = 4: окно 9 областей — три звена; 2 потока: (0) и (12), потом (4), потом (8)
		assertEquals(30, AreaSim.maxWindow(a, c, 4));
		assertEquals(30, span(a, 2, 4));
		assertEquals(1, AreaSim.groups(a, c, 4).groups());
		// r = 1: никто ни с кем — все сразу
		assertEquals(10, span(a, 4, 1));
		assertEquals(4, AreaSim.groups(a, c, 1).groups());
	}
}
