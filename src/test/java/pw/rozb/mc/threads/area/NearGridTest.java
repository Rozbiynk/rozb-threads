package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NearGridTest {
	/** Подобие игрока: позиция и «не наблюдатель». */
	static final class Pt {
		double x, y, z;
		boolean ok = true;

		Pt(double x, double y, double z) {
			this.x = x;
			this.y = y;
			this.z = z;
		}
	}

	/** Расстояние тем же выражением, что {@code Entity.distanceToSqr(x, y, z)}. */
	static final NearGrid.Source<Pt> SRC = new NearGrid.Source<>() {
		@Override
		public boolean eligible(Pt p) {
			return p.ok;
		}

		@Override
		public double distSq(Pt p, double x, double y, double z) {
			double xd = p.x - x, yd = p.y - y, zd = p.z - z;
			return xd * xd + yd * yd + zd * zd;
		}
	};

	/** Полный перебор — слово в слово ванильный {@code EntityGetter.getNearestPlayer} с дальностью меньше нуля. */
	static Pt brute(List<Pt> list, double x, double y, double z) {
		double best = -1.0;
		Pt result = null;
		for (Pt p : list) {
			if (SRC.eligible(p)) {
				double dist = SRC.distSq(p, x, y, z);
				if (best == -1.0 || dist < best) {
					best = dist;
					result = p;
				}
			}
		}
		return result;
	}

	static NearGrid<Pt> grid(List<Pt> list, int shift, int rings) {
		long[] cells = new long[list.size()];
		for (int i = 0; i < cells.length; i++) cells[i] = NearGrid.cell(list.get(i).x, list.get(i).z, shift);
		return new NearGrid<>(list, cells, shift, rings);
	}

	/** Координата: то дробная, то ровно на границе клетки или блока — там ошибки с округлением и знаком. */
	static double coord(Random rnd, int span, int cell) {
		return switch (rnd.nextInt(6)) {
			case 0 -> (double) (rnd.nextInt(2 * span / cell + 1) - span / cell) * cell;
			case 1 -> rnd.nextInt(2 * span + 1) - span;
			case 2 -> rnd.nextInt(2 * span + 1) - span + 0.5;
			default -> (rnd.nextDouble() * 2 - 1) * span;
		};
	}

	@Test
	void sameAsFullScanOnRandomData() {
		Random rnd = new Random(20261127);
		long asked = 0, answered = 0, mustAnswer = 0;
		for (int round = 0; round < 3000; round++) {
			int shift = 3 + rnd.nextInt(4), rings = 1 + rnd.nextInt(3), cell = 1 << shift;
			// то тесная толпа, то разбросанные одиночки: работают и ответ с первого кольца, и отказ
			int span = cell * (1 + rnd.nextInt(12));
			int n = rnd.nextInt(60);
			List<Pt> list = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				Pt p = new Pt(coord(rnd, span, cell), (rnd.nextDouble() * 2 - 1) * cell * 2, coord(rnd, span, cell));
				p.ok = rnd.nextInt(5) != 0;
				// двойники в той же точке: выбор между равноудалёнными должен идти по порядку списка
				if (i > 0 && rnd.nextInt(8) == 0) {
					Pt twin = list.get(rnd.nextInt(i));
					p.x = twin.x;
					p.y = twin.y;
					p.z = twin.z;
				}
				list.add(p);
			}
			NearGrid<Pt> g = grid(list, shift, rings);
			for (int q = 0; q < 40; q++) {
				double x = coord(rnd, span + cell, cell), y = (rnd.nextDouble() * 2 - 1) * cell * 3, z = coord(rnd, span + cell, cell);
				Pt want = brute(list, x, y, z);
				Pt got = g.nearest(x, y, z, SRC);
				asked++;
				// ответил — обязан совпасть с перебором, до объекта
				if (got != null) {
					answered++;
					assertSame(want, got, "раунд " + round + ", точка " + x + " " + y + " " + z);
				}
				// ближайший строго ближе границы последнего кольца — отказаться нельзя
				if (want != null && SRC.distSq(want, x, y, z) < g.limitSq(rings)) {
					mustAnswer++;
					assertNotNull(got, "раунд " + round + ": ближайший в пределах колец, а сетка отказалась");
				}
			}
		}
		// проверка не вырожденная: сетка и отвечала, и отказывалась
		assertTrue(answered > asked / 4, "ответов " + answered + " из " + asked);
		assertTrue(answered < asked, "сетка ни разу не отказалась");
		assertEquals(mustAnswer, answered, "сетка отвечает ровно тогда, когда ближайший ближе границы последнего кольца");
	}

	@Test
	void farPlayersDoNotChangeTheAnswer() {
		// 50 игроков по базам через 1000 блоков, клетка 256, два кольца — как в моде
		List<Pt> list = new ArrayList<>();
		for (int i = 0; i < 50; i++) list.add(new Pt(i % 10 * 1000 - 4000 + 0.5, 64, i / 10 * 1000 - 2000 + 0.5));
		NearGrid<Pt> g = grid(list, 8, 2);
		Random rnd = new Random(7);
		for (Pt p : list) {
			for (int q = 0; q < 200; q++) {
				// точка попытки: до 170 блоков по горизонтали от игрока, по высоте — весь мир
				double x = p.x + rnd.nextInt(341) - 170, y = rnd.nextInt(384) - 64, z = p.z + rnd.nextInt(341) - 170;
				assertSame(brute(list, x, y, z), g.nearest(x, y, z, SRC));
			}
		}
	}

	@Test
	void tieGoesToFirstInList() {
		Pt a = new Pt(10, 5, 10), b = new Pt(10, 5, 10), c = new Pt(-10, 5, 10);
		List<Pt> list = List.of(a, b, c);
		NearGrid<Pt> g = grid(list, 4, 2);
		assertSame(a, g.nearest(10, 5, 10, SRC));
		// равноудалены a, b и c: первый по списку
		assertSame(a, g.nearest(0, 5, 10, SRC));
		a.ok = false;
		assertSame(b, g.nearest(0, 5, 10, SRC));
		b.ok = false;
		assertSame(c, g.nearest(0, 5, 10, SRC));
	}

	@Test
	void eligibilityAndHeightAreReadAtQueryTime() {
		Pt near = new Pt(3, 0, 3), far = new Pt(20, 0, 3);
		List<Pt> list = List.of(far, near);
		NearGrid<Pt> g = grid(list, 4, 2);
		assertSame(near, g.nearest(0, 0, 0, SRC));
		near.ok = false;
		assertSame(far, g.nearest(0, 0, 0, SRC));
		near.ok = true;
		// высота в раскладку не входит: меняется — ответ считается по новой
		near.y = 30;
		assertSame(brute(list, 0, 0, 0), g.nearest(0, 0, 0, SRC));
		assertSame(far, g.nearest(0, 0, 0, SRC));
	}

	@Test
	void refusesWhenNotProvable() {
		Pt p = new Pt(100, 0, 0);
		List<Pt> list = List.of(p);
		// клетка 16, одно кольцо: игрок в 100 блоках — вне кандидатов
		assertNull(grid(list, 4, 1).nearest(0, 0, 0, SRC));
		// в кандидатах (соседняя клетка), но из-за высоты не ближе границы кольца — тоже отказ
		Pt q = new Pt(31.5, 0, 0);
		assertNull(grid(List.of(q), 4, 1).nearest(0, 40, 0, SRC));
		assertSame(q, grid(List.of(q), 4, 1).nearest(16, 0, 0, SRC));
		// никто не подходит — тоже «не знаю»: кто-то подходящий может стоять вне кандидатов
		p.ok = false;
		assertNull(grid(list, 4, 3).nearest(100, 0, 0, SRC));
		// пусто
		assertNull(grid(List.of(), 4, 2).nearest(0, 0, 0, SRC));
	}

	@Test
	void exactlyOnTheRingLimitIsRefused() {
		// расстояние ровно 16 при клетке 16: границу надо пройти строго, иначе игрок вне кандидатов мог бы сравняться
		Pt p = new Pt(16, 0, 0);
		NearGrid<Pt> g = grid(List.of(p), 4, 1);
		assertEquals(256.0, g.limitSq(1));
		assertNull(g.nearest(0, 0, 0, SRC));
		assertSame(p, g.nearest(0.5, 0, 0, SRC));
		assertSame(p, grid(List.of(p), 4, 2).nearest(0, 0, 0, SRC));
	}

	@Test
	void nanDistanceGoesToFullScan() {
		// перебор взял бы первого подходящего даже с NaN в расстоянии; сетка за такой ответ не ручается
		Pt p = new Pt(1, Double.NaN, 1);
		assertSame(p, brute(List.of(p), 0, 0, 0));
		assertNull(grid(List.of(p), 4, 2).nearest(0, 0, 0, SRC));
	}

	@Test
	void coordinatesOutsideTheGrid() {
		assertTrue(NearGrid.valid(0) && NearGrid.valid(-2.9999984E7) && NearGrid.valid(2.9999984E7));
		assertFalse(NearGrid.valid(Double.NaN));
		assertFalse(NearGrid.valid(Double.POSITIVE_INFINITY));
		assertFalse(NearGrid.valid(NearGrid.MAX_COORD));
		Pt p = new Pt(1, 0, 1);
		NearGrid<Pt> g = grid(List.of(p), 4, 2);
		assertNull(g.nearest(Double.NaN, 0, 0, SRC));
		assertNull(g.nearest(0, 0, Double.NEGATIVE_INFINITY, SRC));
		assertNull(g.nearest(3e9, 0, 0, SRC));
	}

	@Test
	void cellsOfNegativeCoordinates() {
		assertEquals(NearGrid.cell(-0.5, -0.5, 4), NearGrid.cell(-16, -16, 4));
		assertFalse(NearGrid.cell(-0.5, 0, 4) == NearGrid.cell(0, 0, 4));
		assertFalse(NearGrid.cell(-16.5, 0, 4) == NearGrid.cell(-16, 0, 4));
		assertEquals(NearGrid.cell(15.99, 255.5, 4), NearGrid.cell(0, 240, 4));
		// игрок у края мира
		Pt p = new Pt(-2.9999984E7 + 0.5, 64, 2.9999983E7 + 0.5);
		NearGrid<Pt> g = grid(List.of(p), 8, 2);
		assertSame(p, g.nearest(p.x + 100, 0, p.z - 100, SRC));
	}

	@Test
	void matchesSameItemsInSameCells() {
		Pt a = new Pt(1, 0, 1), b = new Pt(40, 0, 1);
		List<Pt> list = new ArrayList<>(List.of(a, b));
		NearGrid<Pt> g = grid(list, 4, 2);
		long[] cells = {NearGrid.cell(a.x, a.z, 4), NearGrid.cell(b.x, b.z, 4)};
		assertTrue(g.matches(list, cells));
		// буфер клеток длиннее списка — лишнее не читается
		assertTrue(g.matches(list, new long[] {cells[0], cells[1], 77}));
		// сдвиг внутри клетки раскладку не меняет, переход в другую — меняет
		assertTrue(g.matches(list, new long[] {NearGrid.cell(15, 15, 4), cells[1]}));
		assertFalse(g.matches(list, new long[] {NearGrid.cell(16, 1, 4), cells[1]}));
		// другой порядок, другой состав
		assertFalse(g.matches(List.of(b, a), new long[] {cells[1], cells[0]}));
		assertFalse(g.matches(List.of(a), cells));
		assertFalse(g.matches(List.of(a, new Pt(40, 0, 1)), cells));
		assertEquals(2, g.size());
	}
}
