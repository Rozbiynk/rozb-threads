package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaNeighborChainsTest {
	// область (0, 0) при размере 8: замок — блоки −128…255
	private static final long AREA = AreaGrid.key(0, 0);

	@Test
	void insideLockWithMargin() {
		assertTrue(AreaNeighborChains.fits(AREA, 64, 64, 8));
		assertTrue(AreaNeighborChains.fits(AREA, -112, 239, 8));
		assertTrue(AreaNeighborChains.fits(AREA, 239, -112, 8));
	}

	@Test
	void nearLockEdgeGoesToBarrier() {
		assertFalse(AreaNeighborChains.fits(AREA, -113, 64, 8));
		assertFalse(AreaNeighborChains.fits(AREA, 64, 240, 8));
		assertFalse(AreaNeighborChains.fits(AREA, 300, 64, 8));
		assertFalse(AreaNeighborChains.fits(AREA, -1_000_000, 64, 8));
	}

	@Test
	void wireMarginIsArithmetic() {
		// корни 2, сеть 14 шагов, соседи провода 2, допущение для обновлённого блока 16
		assertEquals(34, AreaNeighborChains.WIRE_MARGIN_BLOCKS);
	}

	@Test
	void wireNeedsWiderMargin() {
		// замок −128…255: провод в 34 блоках от края — ещё в замке, в 33 — на барьер
		assertTrue(AreaNeighborChains.wireFits(AREA, -128 + 34, 64, 8));
		assertTrue(AreaNeighborChains.wireFits(AREA, 64, 255 - 34, 8));
		assertFalse(AreaNeighborChains.wireFits(AREA, -128 + 33, 64, 8));
		assertFalse(AreaNeighborChains.wireFits(AREA, 64, 255 - 33, 8));
		// то, что проходит ванильный запас 16, проводу AC может не хватить
		assertTrue(AreaNeighborChains.fits(AREA, -128 + 20, 64, 8));
		assertFalse(AreaNeighborChains.wireFits(AREA, -128 + 20, 64, 8));
	}
}
