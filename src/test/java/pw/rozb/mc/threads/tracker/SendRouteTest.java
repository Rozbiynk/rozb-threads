package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SendRouteTest {
	private TrackerPool pool;

	@AfterEach
	void close() {
		if (pool != null) pool.close();
		TrackerPool.forgetHungWorkerForTests();
	}

	@Test
	void decisionByThreadSlotAndEpoch() {
		// поток не тикает трекер в пуле — обычная рассылка, что бы ни было с шагом
		assertEquals(SendRoute.DIRECT, SendRoute.decide(-1, 0, 0));
		assertEquals(SendRoute.DIRECT, SendRoute.decide(-1, 7, 7));
		// шаг этого тика фазы идёт — в буфер
		assertEquals(SendRoute.BUFFER, SendRoute.decide(0, 7, 7));
		assertEquals(SendRoute.BUFFER, SendRoute.decide(300, 7, 7));
		// шаг кончился (таймаут) или идёт уже другой тик фазы — выбросить, напрямую никогда
		assertEquals(SendRoute.DROP, SendRoute.decide(3, 7, 0));
		assertEquals(SendRoute.DROP, SendRoute.decide(3, 7, 8));
		// тик, начатый вне шага (номер 0 фазы не выдаёт), в буфер не пишет даже при «шаг не идёт»
		assertEquals(SendRoute.DROP, SendRoute.decide(3, 0, 0));
	}

	@Test
	void workerOutsideItsTickSendsDirectly() throws Exception {
		pool = new TrackerPool(1, "r-", null);
		SendBuffer buf = new SendBuffer();
		buf.stepEpoch = 5;
		AtomicIntegerArray route = new AtomicIntegerArray(new int[] {-9, -9});
		CountDownLatch done = new CountDownLatch(1);
		TrackerPool.StepResult r = pool.run("s0", 2, 1, i -> {
			if (!(Thread.currentThread() instanceof TrackerPool.Worker w)) {
				// главный ждёт, пока свою задачу сделает рабочий (иначе мог бы разобрать обе сам)
				assertTrue(done.await(10, TimeUnit.SECONDS));
				return;
			}
			// шаги 0–1, режим full, счёт мобов: номер трекера в потоке не стоит
			route.set(0, SendRoute.fromWorker(w, "t", SendBuffer.TRACKING, "p"));
			SendRoute.enter(w, buf, 5, 1, "t");
			SendRoute.leave(w);
			route.set(1, SendRoute.fromWorker(w, "t", SendBuffer.TRACKING, "p"));
			done.countDown();
		}, 10_000_000_000L);
		assertEquals(TrackerPool.Outcome.DONE, r.outcome());
		assertEquals(SendRoute.DIRECT, route.get(0));
		assertEquals(SendRoute.DIRECT, route.get(1));
		assertTrue(buf.empty(1));
	}

	/**
	 * Рабочий берёт тик трекера, кладёт первый пакет в буфер, зависает; главный уходит по таймауту и закрывает шаг.
	 * Проснувшийся рабочий второй пакет выбрасывает — в буфере только первый, напрямую ничего не ушло.
	 */
	@Test
	void hungWorkerDropsAfterTimeout() throws Exception {
		pool = new TrackerPool(1, "r-", null);
		SendBuffer buf = new SendBuffer();
		int epoch = 11;
		CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), finished = new CountDownLatch(1);
		AtomicIntegerArray route = new AtomicIntegerArray(new int[] {-9, -9});
		AtomicInteger hungIndex = new AtomicInteger(-1);
		List<String> direct = java.util.Collections.synchronizedList(new ArrayList<>());
		buf.stepEpoch = epoch;
		TrackerPool.StepResult r;
		try {
			r = pool.run("s2 тик трекеров", 2, 1, i -> {
				if (!(Thread.currentThread() instanceof TrackerPool.Worker w)) {
					// главный не берёт вторую задачу, пока рабочий не взял свою
					assertTrue(entered.await(10, TimeUnit.SECONDS));
					return;
				}
				hungIndex.set(i);
				SendRoute.enter(w, buf, epoch, i, "t" + i);
				try {
					route.set(0, send(w, "t" + i, "p1", direct));
					entered.countDown();
					release.await();
					route.set(1, send(w, "t" + i, "p2", direct));
				} finally {
					SendRoute.leave(w);
					finished.countDown();
				}
			}, 200_000_000L);
		} finally {
			buf.stepEpoch = 0; // как TrackerPhase.poolTickStep после runStep
		}
		assertEquals(TrackerPool.Outcome.TIMEOUT, r.outcome());
		int s = hungIndex.get();
		assertEquals(1, r.inFlight().length);
		assertEquals(s, r.inFlight()[0]);
		release.countDown();
		assertTrue(finished.await(10, TimeUnit.SECONDS));
		long end = System.nanoTime() + 10_000_000_000L;
		while (!r.settled().test(s) && System.nanoTime() < end) Thread.sleep(5);
		assertTrue(r.settled().test(s));
		assertEquals(SendRoute.BUFFER, route.get(0));
		assertEquals(SendRoute.DROP, route.get(1));
		assertTrue(direct.isEmpty(), direct.toString());
		List<Object> out = new ArrayList<>();
		buf.flush(s, "t" + s, (t, k, p) -> out.add(p));
		assertEquals(List.of("p1"), out);
	}

	/** Как миксин рассылки: DIRECT — ванильная рассылка из этого потока (её здесь быть не должно). */
	private static int send(TrackerPool.Worker w, Object tracker, Object packet, List<String> direct) {
		int r = SendRoute.fromWorker(w, tracker, SendBuffer.TRACKING, packet);
		if (r == SendRoute.DIRECT) direct.add(tracker + ":" + packet);
		return r;
	}
}
