package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaShakeTest {
	@Test
	void parse() {
		assertNull(AreaShake.parse(null));
		assertNull(AreaShake.parse(""));
		assertNull(AreaShake.parse("  "));
		assertNull(AreaShake.parse("abc"));
		assertNull(AreaShake.parse("0"));
		assertNull(AreaShake.parse("-5"));
		assertEquals(200, AreaShake.parse(" 200 ").micros());
		// больше предела — предел: встряска, а не зависание
		assertEquals(AreaShake.MAX_MICROS, AreaShake.parse("999999999").micros());
	}

	@Test
	void withoutPropertyGlobalIsOff() {
		// тесты идут без -Drozb.threads.debug.shake: точки встряски в коде — пустые
		assertNull(System.getProperty(AreaShake.PROP));
		assertNull(AreaShake.GLOBAL);
		AreaShake.worker();
	}

	@Test
	void pool() {
		assertEquals(6, AreaShake.pool(null, 6));
		assertEquals(6, AreaShake.pool("", 6));
		assertEquals(6, AreaShake.pool("x", 6));
		assertEquals(6, AreaShake.pool("0", 6));
		assertEquals(6, AreaShake.pool("65", 6));
		assertEquals(12, AreaShake.pool("12", 6));
		assertEquals(64, AreaShake.pool("64", 6));
	}

	@Test
	void pausesAreShortAndAboutOneInFour() {
		AreaShake s = new AreaShake(50);
		long t = System.nanoTime();
		for (int i = 0; i < 4000; i++) s.pause();
		long took = System.nanoTime() - t;
		assertEquals(4000, s.calls());
		// 1 из 4 → около 1000 пауз; допуск широкий, случайность настоящая
		assertTrue(s.pauses() > 700 && s.pauses() < 1300, "пауз " + s.pauses());
		// каждая не дольше 50 мкс плюс промах планировщика: в сумме заведомо меньше 10 с
		assertTrue(took < 10_000_000_000L, "встряска шла " + took / 1_000_000 + " мс");
	}

	@Test
	void describe() {
		assertNull(AreaShake.describe(null, 6, false));
		AreaShake s = new AreaShake(200);
		String line = AreaShake.describe(s, 12, true);
		assertNotNull(line);
		assertTrue(line.contains("встряска до 200 мкс"), line);
		assertTrue(line.contains("пул областей 12"), line);
		assertEquals("пул областей 12 из свойства " + AreaShake.POOL_PROP, AreaShake.describe(null, 12, true));
	}
}
