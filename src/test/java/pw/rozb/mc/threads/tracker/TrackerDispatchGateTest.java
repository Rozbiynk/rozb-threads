package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrackerDispatchGateTest {
	@Test
	void entersByPairsOrTotalTrackedAndHoldsHysteresis() {
		TrackerDispatchGate gate = new TrackerDispatchGate(2000, 2048, true);
		assertFalse(gate.useParallel(1999, 2047));

		// вход по парам
		assertTrue(gate.useParallel(2000, 100));
		// полоса гистерезиса 75%..100% — остаётся в parallel
		assertTrue(gate.useParallel(1500, 100));
		// ниже 75% по обоим критериям — выход
		assertFalse(gate.useParallel(1499, 1535));

		// кейс разбросанных игроков: мало пар, но много трекеров + staging
		assertTrue(gate.useParallel(800, 2048));
		assertTrue(gate.useParallel(800, 1536));
		assertFalse(gate.useParallel(800, 1535));
	}

	@Test
	void ignoresTotalTrackedWhenPoolStep0Disabled() {
		TrackerDispatchGate gate = new TrackerDispatchGate(2000, 2048, false);
		assertFalse(gate.useParallel(800, 5000));
		assertTrue(gate.useParallel(2000, 5000));
		// при выключенном poolStep0 выход зависит только от prevPairs
		assertTrue(gate.useParallel(1500, 5000));
		assertFalse(gate.useParallel(1499, 5000));
	}

	@Test
	void minPairsZeroAlwaysUsesParallel() {
		TrackerDispatchGate gate = new TrackerDispatchGate(0, 2048, false);
		assertTrue(gate.useParallel(0, 0));
		assertTrue(gate.useParallel(10, 10));
	}

	@Test
	void shouldPoolTickRespectsThresholdAndDebugOverrides() {
		assertFalse(TrackerDispatchGate.shouldPoolTick(0, 256, 2000, false));
		assertFalse(TrackerDispatchGate.shouldPoolTick(0, 256, 0, true));
		assertFalse(TrackerDispatchGate.shouldPoolTick(255, 256, 2000, false));
		assertTrue(TrackerDispatchGate.shouldPoolTick(256, 256, 2000, false));
		assertTrue(TrackerDispatchGate.shouldPoolTick(10, 256, 0, false));
		assertTrue(TrackerDispatchGate.shouldPoolTick(10, 256, 2000, true));
	}
}
