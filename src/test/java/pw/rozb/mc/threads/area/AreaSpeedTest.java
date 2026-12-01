package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaSpeedTest {
	@Test
	void limitKeepsReserveInsideLock() {
		// область 8: замок даёт 128 блоков, после перемещения остаётся 48
		assertEquals(80.0, AreaSpeed.limit(8));
		assertEquals(16.0, AreaSpeed.limit(4));
		// маленькие области: четверть замка
		assertEquals(4.0, AreaSpeed.limit(1));
		assertEquals(8.0, AreaSpeed.limit(2));
		assertEquals(12.0, AreaSpeed.limit(3));
		assertEquals(32.0, AreaSpeed.limit(5));
		assertEquals(976.0, AreaSpeed.limit(64));
		for (int n = 1; n <= 64; n++) {
			assertTrue(AreaSpeed.limit(n) >= 4, "порог не должен ловить обычных мобов, область " + n);
			assertTrue(AreaSpeed.limit(n) < 16 * n, "порог меньше расстояния до края замка, область " + n);
			if (n > 1) assertTrue(AreaSpeed.limit(n) > AreaSpeed.limit(n - 1));
		}
	}

	@Test
	void ordinaryMobsAreNotFast() {
		for (int n : new int[] {4, 8}) {
			double limit = AreaSpeed.limit(n);
			assertFalse(AreaSpeed.fast(0, 0, limit));
			assertFalse(AreaSpeed.fast(0.3, -0.3, limit));     // ходьба
			assertFalse(AreaSpeed.fast(0.71, 0, limit));       // самая быстрая лошадь
			assertFalse(AreaSpeed.fast(-1.0, 1.0, limit));     // отбрасывание взрывом
			assertFalse(AreaSpeed.fast(3.6, 0, limit));        // лодка на синем льду
			assertFalse(AreaSpeed.fast(0, -10.0, limit));
			assertFalse(AreaSpeed.fast(limit, -limit, limit)); // ровно порог — ещё в области
		}
	}

	@Test
	void cannonsAreFast() {
		assertTrue(AreaSpeed.fast(16.5, 0, AreaSpeed.limit(4)));
		assertTrue(AreaSpeed.fast(0, -17, AreaSpeed.limit(4)));
		assertFalse(AreaSpeed.fast(17, 17, AreaSpeed.limit(8)));
		assertTrue(AreaSpeed.fast(-80.01, 0, AreaSpeed.limit(8)));
		assertTrue(AreaSpeed.fast(0, 500, AreaSpeed.limit(8)));
	}

	@Test
	void notANumberGoesToMainThread() {
		double limit = AreaSpeed.limit(8);
		assertTrue(AreaSpeed.fast(Double.NaN, 0, limit));
		assertTrue(AreaSpeed.fast(0, Double.NaN, limit));
		assertTrue(AreaSpeed.fast(Double.POSITIVE_INFINITY, 0, limit));
		assertTrue(AreaSpeed.fast(0, Double.NEGATIVE_INFINITY, limit));
	}

	@Test
	void borderStrip() {
		// область 8 чанков — 128 блоков; полоса 3 блока плюс путь за тик
		assertFalse(AreaSpeed.nearBorder(64, 64, 0, 0, 8));
		assertFalse(AreaSpeed.nearBorder(3.0, 125.0, 0, 0, 8));
		assertTrue(AreaSpeed.nearBorder(2.9, 64, 0, 0, 8));
		assertTrue(AreaSpeed.nearBorder(64, 125.1, 0, 0, 8));
		// отрицательные координаты: область −1 занимает −128…0
		assertTrue(AreaSpeed.nearBorder(-1.0, -64, 0, 0, 8));
		assertTrue(AreaSpeed.nearBorder(-127.5, -64, 0, 0, 8));
		assertFalse(AreaSpeed.nearBorder(-64, -64, 0, 0, 8));
		// скорость расширяет полосу по обеим осям
		assertFalse(AreaSpeed.nearBorder(4.0, 64, 0.9, 0, 8));
		assertTrue(AreaSpeed.nearBorder(4.0, 64, 0, -1.5, 8));
		// другая сторона области и другой размер
		assertTrue(AreaSpeed.nearBorder(64 + 62, 20, 0, 0, 4));
		assertFalse(AreaSpeed.nearBorder(64 + 32, 32, 0, 0, 4));
		assertTrue(AreaSpeed.nearBorder(Double.NaN, 0, 0, 0, 8));
		assertTrue(AreaSpeed.nearBorder(64, 64, Double.NaN, 0, 8));
	}

	@Test
	void selfBoostFromAttributes() {
		double limit = AreaSpeed.limit(8);
		// обычные мобы: ходьба 0,25, лошадь 0,34, бег с паникой (×2) и эффект скорости 255 (атрибут около 13)
		assertFalse(AreaSpeed.fast(0.1, 0, 0.5, 0.25, limit));
		assertFalse(AreaSpeed.fast(0.71, 0, 0.68, 0.3375, limit));
		assertFalse(AreaSpeed.fast(0, 0, 26.0, 13.0, limit));
		// /attribute movement_speed 1024: за свой тик моб уйдёт за замок
		assertTrue(AreaSpeed.fast(0, 0, 0, 1024, limit));
		assertTrue(AreaSpeed.fast(0, 0, 100, 0.25, limit));
		// добавка складывается со скоростью, что уже есть, и ход назад — та же величина
		assertTrue(AreaSpeed.fast(75, 0, 0, 2, limit));
		assertTrue(AreaSpeed.fast(0, 0, -100, 0, limit));
		assertTrue(AreaSpeed.fast(0, 0, Double.NaN, 0.25, limit));
		assertTrue(AreaSpeed.fast(0, 0, 0.1, Double.NaN, limit));
	}

	@Test
	void tntStripIsWiderByExplosionBox() {
		// динамит силы 4: полоса 3 + 9 = 12 блоков
		assertFalse(AreaSpeed.nearBorder(12.0, 64, 0, 0, 8, 9));
		assertTrue(AreaSpeed.nearBorder(11.9, 64, 0, 0, 8, 9));
		assertTrue(AreaSpeed.nearBorder(64, 116.5, 0, 0, 8, 9));
		assertFalse(AreaSpeed.nearBorder(64, 64, 0, 0, 8, 9));
		// сила 128 из NBT: коробка шире области — динамит всегда у границы
		assertTrue(AreaSpeed.nearBorder(64, 64, 0, 0, 8, 257));
		assertTrue(AreaSpeed.nearBorder(64, 64, 0, 0, 8, Double.NaN));
	}
}
