package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AllayNoteblockTest {
	@Test
	void freshNoIsGiven() {
		// барьер тика 100 сказал «нет», проверка в тике 101
		assertTrue(AllayNoteblock.gone(true, false, 100, 101));
		// тот же тик — тоже свежий
		assertTrue(AllayNoteblock.gone(true, false, 100, 100));
	}

	@Test
	void staleNoIsUnknown() {
		// тихоня проверяет блок не каждый тик: за 50 тиков блок могли поставить снова
		assertFalse(AllayNoteblock.gone(true, false, 100, 150));
		assertFalse(AllayNoteblock.gone(true, false, 100, 102));
	}

	@Test
	void otherPositionOrYesIsNotGone() {
		assertFalse(AllayNoteblock.gone(false, false, 100, 101));
		assertFalse(AllayNoteblock.gone(true, true, 100, 101));
	}

	@Test
	void timeBackwardsIsUnknown() {
		// ответ «из будущего» не доверяется
		assertFalse(AllayNoteblock.gone(true, false, 200, 100));
	}
}
