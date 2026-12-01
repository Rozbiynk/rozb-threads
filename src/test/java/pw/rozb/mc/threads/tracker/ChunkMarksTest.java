package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChunkMarksTest {
	private TrackerPool pool;

	@AfterEach
	void close() {
		if (pool != null) pool.close();
	}

	/** Отметки из шага пула читаются по возрастанию и убыванию номера, какой бы поток какой кусок ни взял. */
	@Test
	void orderIndependentOfThreads() {
		pool = new TrackerPool(4, "t-", null);
		ChunkMarks m = new ChunkMarks();
		Random rnd = new Random(7);
		for (int round = 0; round < 300; round++) {
			int items = rnd.nextInt(5000);
			int chunk = 1 + rnd.nextInt(300);
			boolean[] want = new boolean[items];
			for (int i = 0; i < items; i++) want[i] = rnd.nextInt(5) == 0;
			m.reset(items, chunk);
			TrackerPool.StepResult r = pool.run("s", items, chunk, i -> {
				if (want[i]) m.mark(i);
			}, 10_000_000_000L);
			assertEquals(TrackerPool.Outcome.DONE, r.outcome());
			List<Integer> expected = new ArrayList<>();
			for (int i = 0; i < items; i++) if (want[i]) expected.add(i);
			List<Integer> up = new ArrayList<>();
			for (int c = 0; c < m.chunks(); c++) for (int k = 0; k < m.count(c); k++) up.add(m.at(c, k));
			assertEquals(expected, up, "раунд " + round);
			List<Integer> down = new ArrayList<>();
			for (int c = m.chunks() - 1; c >= 0; c--) for (int k = m.count(c) - 1; k >= 0; k--) down.add(m.at(c, k));
			java.util.Collections.reverse(expected);
			assertEquals(expected, down, "раунд " + round);
			assertEquals(expected.size(), m.size());
		}
	}

	@Test
	void resetClearsCounts() {
		ChunkMarks m = new ChunkMarks();
		m.reset(10, 4);
		m.mark(1);
		m.mark(9);
		assertEquals(2, m.size());
		m.reset(10, 4);
		assertEquals(0, m.size());
		m.reset(0, 4);
		assertEquals(0, m.chunks());
	}
}
