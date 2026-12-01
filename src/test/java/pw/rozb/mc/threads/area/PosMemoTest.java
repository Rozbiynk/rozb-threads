package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class PosMemoTest {
	private static final Object LEVEL = new Object(), OTHER_LEVEL = new Object(), MONSTER = "monster", CREATURE = "creature";

	@Test
	void recallsOnceForTheSameKey() {
		PosMemo<String> m = new PosMemo<>();
		assertNull(m.recall(LEVEL, MONSTER, 1, 2, 3));
		m.remember(LEVEL, MONSTER, 1, 2, 3, "list");
		assertSame("list", m.recall(LEVEL, MONSTER, 1, 2, 3));
		// одноразовая: второй раз считать заново
		assertNull(m.recall(LEVEL, MONSTER, 1, 2, 3));
	}

	@Test
	void otherKeyMissesAndStillClears() {
		Object[][] others = {
			{OTHER_LEVEL, MONSTER, 1, 2, 3}, {LEVEL, CREATURE, 1, 2, 3}, {LEVEL, MONSTER, 0, 2, 3}, {LEVEL, MONSTER, 1, 0, 3},
			{LEVEL, MONSTER, 1, 2, 0}};
		for (Object[] k : others) {
			PosMemo<String> m = new PosMemo<>();
			m.remember(LEVEL, MONSTER, 1, 2, 3, "list");
			assertNull(m.recall(k[0], k[1], (int) k[2], (int) k[3], (int) k[4]));
			// промах тоже стирает: после чужой проверки своя точка считается заново
			assertNull(m.recall(LEVEL, MONSTER, 1, 2, 3));
		}
	}

	@Test
	void laterRememberReplacesEarlier() {
		PosMemo<String> m = new PosMemo<>();
		m.remember(LEVEL, MONSTER, 1, 2, 3, "first");
		m.remember(LEVEL, MONSTER, 4, 5, 6, "second");
		assertNull(m.recall(LEVEL, MONSTER, 1, 2, 3));
		m.remember(LEVEL, MONSTER, 1, 2, 3, "first");
		m.remember(LEVEL, MONSTER, 4, 5, 6, "second");
		assertSame("second", m.recall(LEVEL, MONSTER, 4, 5, 6));
	}
}
