package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaMovedTest {
	private static final double LIMIT = AreaSpeed.limit(8);

	@Test
	void farOnlyBeyondSpeedLimit() {
		// проверка на сервере: житель с /tp 0 → 295, волк, телепортированный к владельцу с 300,300 к 0,0
		assertTrue(AreaMoved.far(0.5, 0.5, 295.5, 0.5, LIMIT));
		assertTrue(AreaMoved.far(300.5, 300.5, 1.5, -0.5, LIMIT));
		// обычный шаг, телепорт питомца от 12 блоков, эндермен (до 32) — не перенос
		assertFalse(AreaMoved.far(10.2, 10.2, 10.5, 9.9, LIMIT));
		assertFalse(AreaMoved.far(0, 0, 12, -12, LIMIT));
		assertFalse(AreaMoved.far(0, 0, -32, 32, LIMIT));
		// ровно порог — ещё не перенос, чуть дальше — перенос; по любой оси
		assertFalse(AreaMoved.far(0, 0, LIMIT, -LIMIT, LIMIT));
		assertTrue(AreaMoved.far(0, 0, LIMIT + 0.01, 0, LIMIT));
		assertTrue(AreaMoved.far(0, 0, 0, -LIMIT - 0.01, LIMIT));
	}

	@Test
	void noTickYetIsNotFarAndNaNPositionIs() {
		// новая или только загруженная сущность: прошлого тика нет — старого места тоже
		assertFalse(AreaMoved.far(Double.NaN, Double.NaN, 1e6, 1e6, LIMIT));
		assertFalse(AreaMoved.far(Double.NaN, 0, 1e6, 0, LIMIT));
		assertTrue(AreaMoved.far(0, 0, Double.NaN, 0, LIMIT));
		assertTrue(AreaMoved.far(0, 0, 0, Double.NaN, LIMIT));
	}

	@Test
	void lockBoundsWithMargin() {
		// область 2,0 при размере 8: замок — блоки x 128…511, z −128…255 (краш жителя: узел пути в чанке 1,0 — за ним)
		long a = AreaGrid.key(2, 0);
		assertFalse(AreaMoved.inLock(a, 20.5, 0.5, 8, AreaMoved.MARGIN_BLOCKS));
		assertTrue(AreaMoved.inLock(a, 295.5, 0.5, 8, AreaMoved.MARGIN_BLOCKS));
		assertTrue(AreaMoved.inLock(a, 128, -128, 8, 0));
		assertFalse(AreaMoved.inLock(a, 127.99, 0, 8, 0));
		assertFalse(AreaMoved.inLock(a, 512, 0, 8, 0));
		assertTrue(AreaMoved.inLock(a, 511.99, 255.99, 8, 0));
		assertFalse(AreaMoved.inLock(a, 143.99, 0, 8, 16));
		assertTrue(AreaMoved.inLock(a, 144, 0, 8, 16));
		assertTrue(AreaMoved.inLock(a, 495.99, 0, 8, 16));
		assertFalse(AreaMoved.inLock(a, 496, 0, 8, 16));
		// волк: область −1,−1, опорный блок со старого места 300,300 (чанк 18,18) — за замком
		long w = AreaGrid.key(-1, -1);
		assertFalse(AreaMoved.inLock(w, 300.5, 300.5, 8, AreaMoved.MARGIN_BLOCKS));
		assertTrue(AreaMoved.inLock(w, 0.5, 1.5, 8, AreaMoved.MARGIN_BLOCKS));
		assertFalse(AreaMoved.inLock(w, Double.NaN, 0, 8, 0));
	}

	@Test
	void lockMatchesAreaGridOwns() {
		Random r = new Random(42);
		for (int size : new int[] {1, 4, 8, 16}) {
			for (int i = 0; i < 20_000; i++) {
				long a = AreaGrid.key(r.nextInt(41) - 20, r.nextInt(41) - 20);
				double x = (r.nextDouble() - 0.5) * 16 * size * 50, z = (r.nextDouble() - 0.5) * 16 * size * 50;
				boolean owns = AreaGrid.owns(a, Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16), size);
				assertEquals(owns, AreaMoved.inLock(a, x, z, size, 0), "область " + AreaGrid.text(a) + ", точка " + x + "," + z);
			}
		}
	}

	@Test
	void moveUpToLimitKeepsOldSurroundingsInsideLock() {
		// перенос не дальше порога: всё в пределах запаса от прежнего места остаётся в замке новой области — такой
		// перенос короткий, на главный поток он уводит, только если ссылка лежит дальше запаса
		Random r = new Random(7);
		int size = 8;
		double side = 16.0 * size;
		for (int i = 0; i < 100_000; i++) {
			double x = (r.nextDouble() - 0.5) * side * 40, z = (r.nextDouble() - 0.5) * side * 40;
			long a = AreaGrid.ofChunk(Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16), size);
			double fromX = x + (r.nextDouble() * 2 - 1) * LIMIT, fromZ = z + (r.nextDouble() * 2 - 1) * LIMIT;
			assertFalse(AreaMoved.far(fromX, fromZ, x, z, LIMIT));
			double refX = fromX + (r.nextDouble() * 2 - 1) * (AreaSpeed.RESERVE_BLOCKS - 1);
			double refZ = fromZ + (r.nextDouble() * 2 - 1) * (AreaSpeed.RESERVE_BLOCKS - 1);
			assertTrue(AreaMoved.inLock(a, refX, refZ, size, 0), "сущность " + x + "," + z + ", старое место " + fromX + "," + fromZ);
		}
	}

	@Test
	void jumpKinds() {
		// шаг и поршень — не перенос; дальше двух блоков — короткий; дальше порога скорости — дальний
		assertEquals(AreaMoved.Jump.NONE, AreaMoved.jump(10.2, 10.2, 10.5, 9.9, LIMIT));
		assertEquals(AreaMoved.Jump.NONE, AreaMoved.jump(0, 0, 2, -2, LIMIT));
		assertEquals(AreaMoved.Jump.SHORT, AreaMoved.jump(0, 0, 2.01, 0, LIMIT));
		// эндермен ±32, питомец к владельцу с 12 блоков, хорус ±8
		assertEquals(AreaMoved.Jump.SHORT, AreaMoved.jump(0, 0, -32, 32, LIMIT));
		assertEquals(AreaMoved.Jump.SHORT, AreaMoved.jump(0, 0, 12, -12, LIMIT));
		assertEquals(AreaMoved.Jump.SHORT, AreaMoved.jump(5, 5, 13, -3, LIMIT));
		assertEquals(AreaMoved.Jump.SHORT, AreaMoved.jump(0, 0, LIMIT, -LIMIT, LIMIT));
		assertEquals(AreaMoved.Jump.FAR, AreaMoved.jump(0, 0, LIMIT + 0.01, 0, LIMIT));
		assertEquals(AreaMoved.Jump.FAR, AreaMoved.jump(300.5, 300.5, 1.5, -0.5, LIMIT));
		// тика не было — не перенос, место не-число — дальний
		assertEquals(AreaMoved.Jump.NONE, AreaMoved.jump(Double.NaN, Double.NaN, 1e6, 1e6, LIMIT));
		assertEquals(AreaMoved.Jump.FAR, AreaMoved.jump(0, 0, Double.NaN, 0, LIMIT));
	}

	@Test
	void shortJumpAcrossCornerLeavesFarReferencesOutside() {
		// короткий перенос через угол области: сущность в области 1,1 (207, 207) идёт на восток, путь впереди до 260
		// (путь жителя до 48 + 8), её переносят на 80 по обеим осям в угол области 0,0 (127, 127). Замок новой области —
		// блоки −128…255, с полосой −112…239: опорный блок старого места внутри, а узлы пути дальше 33 блоков впереди
		// старого места — уже за ним. Запаса 48 хватает только на то, что лежит ближе к старому месту
		long a = AreaGrid.ofChunk(127 >> 4, 127 >> 4, 8);
		assertEquals(AreaGrid.key(0, 0), a);
		assertEquals(AreaMoved.Jump.SHORT, AreaMoved.jump(207, 207, 127, 127, LIMIT));
		assertTrue(AreaMoved.inLock(a, 207.5, 206.5, 8, AreaMoved.MARGIN_BLOCKS));
		assertTrue(AreaMoved.inLock(a, 207 + 32, 207, 8, AreaMoved.MARGIN_BLOCKS));
		assertFalse(AreaMoved.inLock(a, 207 + 40, 207, 8, AreaMoved.MARGIN_BLOCKS));
		assertFalse(AreaMoved.inLock(a, 207 + 40, 207 + 40, 8, AreaMoved.MARGIN_BLOCKS));
		// тот же сдвиг внутри одной области (0,0 → 80,80) старого места из замка не выносит ничего ближе 128 блоков
		long same = AreaGrid.ofChunk(80 >> 4, 80 >> 4, 8);
		assertEquals(AreaGrid.key(0, 0), same);
		assertTrue(AreaMoved.inLock(same, 0 - 100, 0 + 100, 8, AreaMoved.MARGIN_BLOCKS));
	}

	@Test
	void sameAreaJumpKeepsOldLock() {
		// перенос в пределах своей области: замок тот же, всё, что было в замке на старом месте, в нём и осталось
		Random r = new Random(11);
		int size = 8;
		double side = 16.0 * size;
		for (int i = 0; i < 50_000; i++) {
			double x = r.nextDouble() * side, z = r.nextDouble() * side;
			double fromX = r.nextDouble() * side, fromZ = r.nextDouble() * side;
			long a = AreaGrid.ofChunk(Math.floorDiv((int) Math.floor(x), 16), Math.floorDiv((int) Math.floor(z), 16), size);
			long old = AreaGrid.ofChunk(Math.floorDiv((int) Math.floor(fromX), 16), Math.floorDiv((int) Math.floor(fromZ), 16), size);
			assertEquals(old, a);
			double refX = (r.nextDouble() * 3 - 1) * side, refZ = (r.nextDouble() * 3 - 1) * side;
			assertEquals(AreaMoved.inLock(old, refX, refZ, size, 0), AreaMoved.inLock(a, refX, refZ, size, 0));
		}
	}

	@Test
	void exitCondition() {
		// сидящий питомец: цель «сидеть» идёт, ссылок нет (все в замке) — не держит ни в срок, ни после
		assertFalse(AreaMoved.holdsRun(true, true, true, true));
		assertFalse(AreaMoved.holdsRun(true, true, true, false));
		// идущая ванильная цель со ссылкой за замком (блок у старого места, владелец далеко) — держит и после срока
		assertTrue(AreaMoved.holdsRun(true, true, false, true));
		assertTrue(AreaMoved.holdsRun(true, true, false, false));
		// чужая идущая цель — держит весь срок, потом только ссылкой за замком
		assertTrue(AreaMoved.holdsRun(true, false, true, true));
		assertFalse(AreaMoved.holdsRun(true, false, true, false));
		assertTrue(AreaMoved.holdsRun(true, false, false, false));
		// стоящая цель (поле пережило stop): держит только в срок и только блоком за замком
		assertTrue(AreaMoved.holdsRun(false, true, false, true));
		assertFalse(AreaMoved.holdsRun(false, true, false, false));
		assertFalse(AreaMoved.holdsRun(false, true, true, true));
		assertFalse(AreaMoved.holdsRun(false, false, true, true));
	}
}
