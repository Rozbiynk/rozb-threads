package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CollectiveDropCaptureTest {
	@AfterEach
	void cleanUp() {
		CollectiveDropCapture.resetCurrentThreadForTest();
	}

	@Test
	void capturesAndClearsDropsInSingleThread() {
		Object mob = new Object();
		Object item1 = new Object();
		Object item2 = new Object();
		Object strayBefore = new Object();
		Object strayAfter = new Object();

		CollectiveDropCapture.recordItem(strayBefore);
		CollectiveDropCapture.start(mob);
		CollectiveDropCapture.recordItem(item1);
		CollectiveDropCapture.recordItem(item2);
		List<Object> captured = CollectiveDropCapture.stop(mob);
		CollectiveDropCapture.recordItem(strayAfter);

		assertEquals(List.of(item1, item2), captured);
		assertTrue(CollectiveDropCapture.stop(mob).isEmpty());
	}

	@Test
	void nestedScopesKeepDropsSeparateInLifoOrder() {
		Object outer = new Object();
		Object inner = new Object();
		Object o1 = new Object();
		Object i1 = new Object();
		Object o2 = new Object();

		CollectiveDropCapture.start(outer);
		CollectiveDropCapture.recordItem(o1);
		CollectiveDropCapture.start(inner);
		CollectiveDropCapture.recordItem(i1);
		assertEquals(List.of(i1), CollectiveDropCapture.stop(inner));

		CollectiveDropCapture.recordItem(o2);
		assertEquals(List.of(o1, o2), CollectiveDropCapture.stop(outer));
	}

	@Test
	void unknownAndNullInputsReturnEmptyMutableLists() {
		CollectiveDropCapture.start(null);
		CollectiveDropCapture.recordItem(null);
		List<Object> nullStop = CollectiveDropCapture.stop(null);
		assertNotNull(nullStop);
		assertTrue(nullStop.isEmpty());
		nullStop.add(new Object());
		assertEquals(1, nullStop.size());

		List<Object> unknown = CollectiveDropCapture.stop(new Object());
		assertTrue(unknown.isEmpty());
	}

	@Test
	void nestingLimitCapsLeakedScope() {
		for (int i = 0; i < CollectiveDropCapture.MAX_NESTING + 10; i++) {
			CollectiveDropCapture.start(new Object());
		}
		Object fresh = new Object();
		Object drop = new Object();
		CollectiveDropCapture.start(fresh);
		CollectiveDropCapture.recordItem(drop);
		assertEquals(List.of(drop), CollectiveDropCapture.stop(fresh));
	}

	@Test
	void concurrentDropCapturesAndStraySpawnsAreIsolatedPerThread() throws Exception {
		int droppers = 4;
		int spawners = 4;
		int cycles = 2000;
		ExecutorService pool = Executors.newFixedThreadPool(droppers + spawners);
		CountDownLatch ready = new CountDownLatch(droppers + spawners);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<Void>> futures = new ArrayList<>();
		try {
			for (int t = 0; t < droppers; t++) {
				int tid = t;
				Callable<Void> task = () -> {
					ready.countDown();
					go.await();
					try {
						for (int i = 0; i < cycles; i++) {
							Object living = "living-" + tid + "-" + i;
							CollectiveDropCapture.start(living);
							int count = (i % 3) + 1;
							List<Object> expected = new ArrayList<>(count);
							for (int k = 0; k < count; k++) {
								Object drop = "drop-" + tid + "-" + i + "-" + k;
								expected.add(drop);
								CollectiveDropCapture.recordItem(drop);
							}
							List<Object> got = CollectiveDropCapture.stop(living);
							assertEquals(expected, got);
						}
					} finally {
						CollectiveDropCapture.resetCurrentThreadForTest();
					}
					return null;
				};
				futures.add(pool.submit(task));
			}
			for (int t = 0; t < spawners; t++) {
				int tid = t;
				Callable<Void> task = () -> {
					ready.countDown();
					go.await();
					try {
						for (int i = 0; i < cycles * 2; i++) {
							CollectiveDropCapture.recordItem("stray-" + tid + "-" + i);
						}
					} finally {
						CollectiveDropCapture.resetCurrentThreadForTest();
					}
					return null;
				};
				futures.add(pool.submit(task));
			}
			ready.await();
			go.countDown();
			for (Future<Void> f : futures) f.get();
		} finally {
			pool.shutdownNow();
		}
	}
}
