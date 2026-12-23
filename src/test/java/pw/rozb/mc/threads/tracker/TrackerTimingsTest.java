package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.PhaseTimer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrackerTimingsTest {
	@Test
	void resetsBetweenTicksAndSkipsMissingSubphases() {
		var t = new TrackerTimings("test");
		var timer = new PhaseTimer();
		t.parNanos = 30;
		t.collectNanos = 4;
		t.step0Pooled = t.replayed = true;
		t.finish(timer, 100, true);
		t.reset();
		t.finish(timer, 50, true);
		t.finish(timer, 40, false);
		var stats = timer.snapshot();
		assertEquals(190, stats.get("трекер test").sumNanos());
		assertEquals(120, stats.get("трекер.последовательно test").sumNanos());
		assertEquals(1, stats.get("трекер.шаг0.сбор test").count());
		assertEquals(1, stats.get("трекер.проигрывание test").count());
	}
}
