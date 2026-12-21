package pw.rozb.mc.threads.save;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpreadScheduleTest {
	private static final long MS = 1_000_000L, S = 1_000_000_000L, TICK = 50 * MS, D = 30 * S;
	/** Начало не с нуля и у переполнения: время сравнивается разностью, как у {@code System.nanoTime}. */
	private static final long T0 = Long.MAX_VALUE - 10 * S;

	private static SpreadSchedule filled(int n, long start, long duration) {
		SpreadSchedule s = new SpreadSchedule(start, duration);
		for (int i = 0; i < n; i++) assertTrue(s.add(i));
		return s;
	}

	/** Прогон по тикам: сколько ключей взято на каждом тике (бюджет — не больше {@code cap} за тик). */
	private static List<Integer> run(SpreadSchedule s, long start, long tick, int ticks, int cap) {
		List<Integer> per = new ArrayList<>();
		for (int t = 1; t <= ticks; t++) {
			long now = start + t * tick;
			int due = s.due(now);
			int take = s.overdue(now) ? due : Math.min(due, cap);
			for (int i = 0; i < take; i++) s.poll();
			per.add(take);
		}
		return per;
	}

	@Test
	void evenTicksSpreadEvenlyAndFinishAtDeadline() {
		for (int n : new int[] {1, 7, 600, 601, 10_000, 28_000}) {
			SpreadSchedule s = filled(n, T0, D);
			List<Integer> per = run(s, T0, TICK, 600, Integer.MAX_VALUE);
			assertTrue(s.isEmpty(), "n=" + n);
			// взято к каждому тику — не дальше одного ключа от прямой «n за 30 с»
			int done = 0;
			for (int t = 1; t <= per.size(); t++) {
				done += per.get(t - 1);
				double line = (double) n * t / 600;
				assertTrue(Math.abs(done - line) <= 1.0, "n=" + n + " тик " + t + ": " + done + " против " + line);
			}
			// порции ровные: размах не больше одного ключа
			int min = per.stream().mapToInt(Integer::intValue).min().orElseThrow();
			int max = per.stream().mapToInt(Integer::intValue).max().orElseThrow();
			assertTrue(max - min <= 1, "n=" + n + ": порции от " + min + " до " + max);
			assertEquals(0, s.lateAt(T0 + D));
		}
	}

	@Test
	void nothingBeforeShareIsDueAndNothingBeforeStart() {
		SpreadSchedule s = filled(10, T0, D);
		assertEquals(0, s.due(T0 - S));
		assertEquals(0, s.due(T0));
		// один ключ из 10 положен через 3 с
		assertEquals(0, s.due(T0 + 2_999 * MS));
		assertEquals(1, s.due(T0 + 3 * S));
		assertEquals(1, s.due(T0 + 3 * S));
		s.poll();
		assertEquals(0, s.due(T0 + 3 * S + MS));
	}

	@Test
	void irregularTicksFollowWallClock() {
		SpreadSchedule s = filled(3000, T0, D);
		long now = T0;
		int done = 0;
		// тики от 10 мс до 2 с: взято к моменту — по прямой от времени, а не от числа тиков
		long[] steps = {10 * MS, 2 * S, 50 * MS, 700 * MS, 1500 * MS, 30 * MS, 2 * S};
		for (int i = 0; now - (T0 + D) < 0; i++) {
			now += steps[i % steps.length];
			int due = s.due(now);
			for (int k = 0; k < due; k++) s.poll();
			done += due;
			if (!s.overdue(now)) {
				double line = 3000.0 * (now - T0) / D;
				assertTrue(Math.abs(done - line) <= 1.0, done + " против " + line);
			}
		}
		assertTrue(s.isEmpty());
	}

	@Test
	void deadlineGivesEverythingLeft() {
		SpreadSchedule s = filled(500, T0, D);
		assertFalse(s.overdue(T0 + D - 1));
		assertTrue(s.overdue(T0 + D));
		assertEquals(500, s.due(T0 + D + 5 * S));
		// тиков не было весь срок — опоздание: всё сверх запаса последней секунды
		assertEquals(500 - (int) Math.ceil(500.0 / 30), s.lateAt(T0 + D + 5 * S));
		for (int i = 0; i < 500; i++) s.poll();
		assertTrue(s.isEmpty());
		assertEquals(0, s.due(T0 + D + 6 * S));
		assertEquals(0, s.lateAt(T0 + D + 6 * S));
	}

	@Test
	void budgetShortfallIsCarriedAndReportedLate() {
		// по расписанию ~17 за тик, бюджет — 5: недобор копится долгом, к сроку остаток уходит разом с опозданием
		SpreadSchedule s = filled(10_000, T0, D);
		List<Integer> per = run(s, T0, TICK, 599, 5);
		assertTrue(per.stream().allMatch(x -> x == 5), per.toString());
		assertEquals(10_000 - 599 * 5, s.remaining());
		// долг виден сразу: следующая порция до срока больше прямой
		int due = s.due(T0 + 599 * TICK + MS);
		assertTrue(due > 10_000 - 599 * 5 - 20, "долг " + due);
		long end = T0 + D;
		assertEquals(s.remaining(), s.due(end));
		assertTrue(s.lateAt(end) > 0);
	}

	@Test
	void shortfallCatchesUpWhenBudgetReturns() {
		// бюджет кончился на 5 с (тики заняты), потом свободно: к сроку проход догнал расписание, опоздания нет
		SpreadSchedule s = filled(6000, T0, D);
		run(s, T0, TICK, 100, 0);
		assertEquals(6000, s.remaining());
		long now = T0 + 100 * TICK;
		for (int t = 101; t <= 600; t++) {
			now = T0 + t * TICK;
			if (t == 600) assertEquals(0, s.lateAt(now), "остаток " + s.remaining());
			int due = s.due(now);
			for (int i = 0; i < due; i++) s.poll();
		}
		assertTrue(s.isEmpty());
		assertEquals(T0 + D, now);
	}

	@Test
	void emptySetIsDoneAtOnce() {
		SpreadSchedule s = new SpreadSchedule(T0, D);
		assertTrue(s.isEmpty());
		assertEquals(0, s.due(T0 + TICK));
		assertEquals(0, s.due(T0 + 2 * D));
		assertEquals(0, s.lateAt(T0 + 2 * D));
		assertEquals(0, s.added());
	}

	@Test
	void addedKeysShareRemainingTimeAndKeepDeadline() {
		// за 10 с из 30 ушла треть из 300; добавлено ещё 200 — 400 оставшихся делят 20 оставшихся секунд поровну
		SpreadSchedule s = filled(300, T0, D);
		List<Integer> first = run(s, T0, TICK, 200, Integer.MAX_VALUE);
		int before = first.stream().mapToInt(Integer::intValue).sum();
		assertTrue(before == 99 || before == 100, "к 10 с ушло " + before);
		for (int i = 1000; i < 1200; i++) s.add(i);
		int rem = s.remaining();
		assertEquals(500 - before, rem);
		assertEquals(500, s.added());
		int done = 0;
		for (int t = 201; t <= 600; t++) {
			int due = s.due(T0 + t * TICK);
			for (int i = 0; i < due; i++) s.poll();
			done += due;
			double line = (double) rem * (t - 200) / 400;
			assertTrue(Math.abs(done - line) <= 1.0, "тик " + t + ": " + done + " против " + line);
		}
		assertTrue(s.isEmpty());
		assertEquals(0, s.lateAt(T0 + D));
	}

	@Test
	void keysAreUniqueAndKeepOrder() {
		SpreadSchedule s = new SpreadSchedule(T0, D);
		assertTrue(s.add(5));
		assertTrue(s.add(-3));
		assertFalse(s.add(5));
		assertTrue(s.add(Long.MIN_VALUE));
		assertEquals(3, s.remaining());
		assertEquals(3, s.added());
		assertEquals(3, s.due(T0 + D));
		assertEquals(5, s.poll());
		assertEquals(-3, s.poll());
		assertEquals(Long.MIN_VALUE, s.poll());
		// отданный ключ можно добавить снова (чанк изменился после записи)
		assertTrue(s.add(5));
		assertEquals(4, s.added());
	}

	@Test
	void keysGoneByTheWayStillCountAsDone() {
		// чанк выгрузили по ходу: ключ отдаётся как обычно (выгрузка пишет чанк сама), расписание не сбивается
		SpreadSchedule s = filled(60, T0, D);
		int saved = 0, skipped = 0;
		for (int t = 1; t <= 600; t++) {
			int due = s.due(T0 + t * TICK);
			for (int i = 0; i < due; i++) {
				long k = s.poll();
				if (k % 3 == 0) skipped++;
				else saved++;
			}
		}
		assertEquals(20, skipped);
		assertEquals(40, saved);
		assertTrue(s.isEmpty());
	}

	@Test
	void pauseShiftsDeadlineAndIsNotLate() {
		// /save-off на 10-й секунде на 2 минуты: после /save-on остаток идёт тем же темпом, срок сдвинут, опоздания нет
		SpreadSchedule s = filled(600, T0, D);
		run(s, T0, TICK, 200, Integer.MAX_VALUE);
		int rem = s.remaining();
		assertTrue(rem == 400 || rem == 401, "к 10 с осталось " + rem);
		long pause = 120 * S;
		s.pause(pause);
		assertEquals(pause, s.pausedNanos());
		assertEquals(T0 + D + pause, s.deadline());
		long resume = T0 + 200 * TICK + pause;
		assertFalse(s.overdue(resume));
		// первый тик после паузы — обычная порция, а не всё разом
		int first = s.due(resume + TICK);
		assertTrue(first >= 1 && first <= 2, "первая порция " + first);
		for (int i = 0; i < first; i++) s.poll();
		int done = first;
		for (int t = 202; t <= 600; t++) {
			long now = T0 + t * TICK + pause;
			if (t == 600) assertEquals(0, s.lateAt(now), "остаток " + s.remaining());
			int due = s.due(now);
			for (int i = 0; i < due; i++) s.poll();
			done += due;
			double line = (double) rem * (t - 200) / 400;
			assertTrue(Math.abs(done - line) <= 1.0, "тик " + t + ": " + done + " против " + line);
		}
		assertTrue(s.isEmpty());
	}

	@Test
	void lateAfterPauseCountsWithoutPause() {
		// пауза 60 с, потом тиков нет до сдвинутого срока: опоздание считается как без паузы
		SpreadSchedule s = filled(500, T0, D);
		s.pause(60 * S);
		s.pause(0);
		s.pause(-5);
		assertEquals(60 * S, s.pausedNanos());
		long end = T0 + D + 60 * S;
		assertFalse(s.overdue(end - 1));
		assertEquals(500 - (int) Math.ceil(500.0 / 30), s.lateAt(end));
	}

	@Test
	void durationMustBePositive() {
		assertThrows(IllegalArgumentException.class, () -> new SpreadSchedule(T0, 0));
		assertThrows(IllegalArgumentException.class, () -> new SpreadSchedule(T0, -1));
		SpreadSchedule one = filled(3, T0, 1);
		assertEquals(3, one.due(T0 + 1));
	}

	@Test
	void formatAutoSavePlannedAndUnplanned() {
		assertEquals(
			"плановое: всего 6120 мс (players 1500, levelData 200, chunks 10 [startSpread 4], entities 4000, worldData 120, savedData 80, scoreboard 40, diskCheck 20, other 150; чанков 1840, энтити-чанков 620, игроков 12, миров 2)",
			SpreadSave.formatAutoSave(true, 6_120_000_000L, 1_500_000_000L, 200_000_000L, 10_000_000L, 4_200_000L,
				4_000_000_000L, 120_000_000L, 80_000_000L, 40_000_000L, 20_000_000L, 1840, 620, 12, 2));
		assertEquals(
			"неплановое: всего 850 мс (players 100, levelData 50, chunks 300 [startSpread 0], entities 350, worldData 10, savedData 15, scoreboard 5, diskCheck 10, other 10; чанков 0, энтити-чанков 0, игроков 0, миров 0)",
			SpreadSave.formatAutoSave(false, 850_000_000L, 100_000_000L, 50_000_000L, 300_000_000L, 0L, 350_000_000L,
				10_000_000L, 15_000_000L, 5_000_000L, 10_000_000L, 0, 0, 0, 0));
	}

	@Test
	void formatAutoSaveClampsOtherAtZeroAndBeginResetsCounters() {
		assertEquals(
			"плановое: всего 10 мс (players 4, levelData 3, chunks 2 [startSpread 0], entities 2, worldData 2, savedData 2, scoreboard 2, diskCheck 2, other 0; чанков 1, энтити-чанков 2, игроков 3, миров 1)",
			SpreadSave.formatAutoSave(true, 10_000_000L, 4_000_000L, 3_000_000L, 2_000_000L, 0L, 2_000_000L,
				2_000_000L, 2_000_000L, 2_000_000L, 2_000_000L, 1, 2, 3, 1));
		SpreadSave.addWorldDataNanos(50_000_000L);
		SpreadSave.addSavedDataNanos(60_000_000L);
		SpreadSave.addScoreboardNanos(70_000_000L);
		SpreadSave.addDiskCheckNanos(80_000_000L);
		SpreadSave.beginAutoSave(true);
		SpreadSave.endAutoSave();
		assertFalse(SpreadSave.inAutoSave());
	}

	@Test
	void spreadPlayersDeduplicatesAndPreservesOrderAndSchedule() {
		SpreadPlayers sp = new SpreadPlayers(T0, D);
		UUID u1 = new UUID(0, 1), u2 = new UUID(0, 2), u3 = new UUID(0, 3);
		assertTrue(sp.add(u1));
		assertFalse(sp.add(u1));
		assertFalse(sp.add(null));
		assertTrue(sp.add(u2));
		assertTrue(sp.add(u3));
		assertEquals(3, sp.added());
		assertEquals(3, sp.remaining());
		// через 10 с из 30 положен 1 из 3
		assertEquals(0, sp.due(T0 + 9 * S));
		assertEquals(1, sp.due(T0 + 10 * S));
		assertEquals(u1, sp.poll());
		assertEquals(2, sp.remaining());
		// пауза сдвигает срок
		sp.pause(5 * S);
		assertEquals(5 * S, sp.pausedNanos());
		assertFalse(sp.overdue(T0 + D + 5 * S - 1));
		assertTrue(sp.overdue(T0 + D + 5 * S));
		assertEquals(2, sp.due(T0 + D + 5 * S));
		assertEquals(u2, sp.poll());
		assertEquals(u3, sp.poll());
		assertTrue(sp.isEmpty());
	}
}
