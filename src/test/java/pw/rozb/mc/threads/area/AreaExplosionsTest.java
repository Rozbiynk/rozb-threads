package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaExplosionsTest {
	private static final int SIZE = 8;
	// область (0, 0) при размере 8 — блоки 0…127, замок — −128…255
	private static final long AREA = AreaGrid.key(0, 0);

	@Test
	void vanillaExplosionsFitFromOwnArea() {
		// иссушитель 7, заряженный крипер 6, динамит 4 — в любой точке своей области
		for (float r : new float[] {1, 3, 4, 5, 6, 7}) {
			for (double x : new double[] {0, 0.5, 64, 127.9}) {
				for (double z : new double[] {0, 64, 127.9}) {
					assertTrue(AreaExplosions.fits(AREA, x, z, r, SIZE), "сила " + r + " в " + x + "," + z);
				}
			}
		}
	}

	@Test
	void hugePowerGoesToBarrier() {
		// огненный шар с ExplosionPower 127, крипер с ExplosionRadius 100
		assertFalse(AreaExplosions.fits(AREA, 64, 64, 127, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 64, 64, 100, SIZE));
		// в середине области запас 192 блока: сила 71 ещё помещается (2 × 71 + 1 + 48 = 191), 72 — нет
		assertTrue(AreaExplosions.fits(AREA, 64, 64, 71, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 64, 64, 72, SIZE));
	}

	@Test
	void edgeOfLockGoesToBarrier() {
		// центр в соседней области у дальнего края замка: даже динамит задевает чужое
		assertFalse(AreaExplosions.fits(AREA, 250, 64, 4, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 64, -125, 4, SIZE));
		assertTrue(AreaExplosions.fits(AREA, 190, 64, 4, SIZE));
	}

	@Test
	void notANumberGoesToBarrier() {
		assertFalse(AreaExplosions.fits(AREA, 64, 64, Float.NaN, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 64, 64, Float.POSITIVE_INFINITY, SIZE));
		assertFalse(AreaExplosions.fits(AREA, Double.NaN, 64, 4, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 64, Double.NEGATIVE_INFINITY, 4, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 64, 64, -1, SIZE));
		assertFalse(AreaExplosions.fits(AREA, 1.0e12, 64, 4, SIZE));
	}
}
