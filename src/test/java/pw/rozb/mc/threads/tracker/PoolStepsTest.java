package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PoolStepsTest {
	@Test
	void averagesPerKind() {
		PoolSteps p = new PoolSteps();
		assertFalse(p.snapshot().any());
		assertTrue(p.snapshot().line().endsWith("шагов не было"));
		// два шага 0: 64 куска по 256 задач, главный взял 8 и 24; рабочий пришёл через 0,1 и 0,3 мс
		p.record(PoolSteps.Kind.STEP0, 64, 64 * 256, 8, 400_000, 100_000, 100_000);
		p.record(PoolSteps.Kind.STEP0, 64, 64 * 256, 24, 600_000, 300_000, 300_000);
		// шаг 1 без рабочих: всё сделал главный
		p.record(PoolSteps.Kind.STEP1, 90, 90, 90, 2_000_000, 0, -1);
		// пустой шаг не считается
		p.record(PoolSteps.Kind.TICK, 0, 0, 0, 0, 0, -1);
		PoolSteps.Snapshot s = p.snapshot();
		assertTrue(s.any());
		assertEquals(2, s.steps(PoolSteps.Kind.STEP0));
		assertEquals(256.0, s.chunk(PoolSteps.Kind.STEP0), 1e-9);
		assertEquals(64.0, s.chunksPerStep(PoolSteps.Kind.STEP0), 1e-9);
		assertEquals(0.25, s.mainShare(PoolSteps.Kind.STEP0), 1e-9);
		assertEquals(0.5, s.mainMs(PoolSteps.Kind.STEP0), 1e-9);
		assertEquals(0.2, s.waitMs(PoolSteps.Kind.STEP0), 1e-9);
		assertEquals(0.2, s.wakeMs(PoolSteps.Kind.STEP0), 1e-9);
		assertEquals(0, s.mainOnlySteps(PoolSteps.Kind.STEP0));
		assertEquals(1.0, s.mainShare(PoolSteps.Kind.STEP1), 1e-9);
		assertEquals(-1, s.wakeMs(PoolSteps.Kind.STEP1), 1e-9);
		assertEquals(1, s.mainOnlySteps(PoolSteps.Kind.STEP1));
		assertEquals(0, s.steps(PoolSteps.Kind.TICK));
		String line = s.line();
		assertTrue(line.contains("шаг 0 — кусков 64,0 по 256,0, главный взял 25%, его доля 0,50 мс, барьер 0,20 мс, первый рабочий через 0,20 мс"), line);
		assertTrue(line.contains("шаг 1 — кусков 90,0 по 1,0, главный взял 100%"), line);
		assertTrue(line.contains("первый рабочий через —, без рабочих 1 из 1"), line);
		assertFalse(line.contains("тик трекеров"), line);
	}
}
