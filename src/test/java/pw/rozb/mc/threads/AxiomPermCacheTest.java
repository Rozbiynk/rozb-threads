package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AxiomPermCacheTest {
	private static final long S = 1_000_000_000L;
	private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);

	/** Настоящая проверка, как её делает обработчик: номер до, результат после. */
	private static boolean check(AxiomPermCache<String> c, UUID id, String v, long now) {
		long seq = c.begin();
		return c.put(id, v, seq, now);
	}

	@Test
	void emptyAndBadArgs() {
		AxiomPermCache<String> c = new AxiomPermCache<>(S);
		assertNull(c.get(A, 0));
		assertEquals(-1, c.ageNanos(A, 0));
		assertThrows(IllegalArgumentException.class, () -> new AxiomPermCache<String>(0));
		assertThrows(IllegalArgumentException.class, () -> c.put(A, null, c.begin(), 0));
	}

	@Test
	void livesExactlyTtl() {
		AxiomPermCache<String> c = new AxiomPermCache<>(S);
		assertTrue(check(c, A, "a1", 10 * S));
		assertEquals("a1", c.get(A, 10 * S));
		assertEquals("a1", c.get(A, 11 * S - 1));
		assertEquals(S - 1, c.ageNanos(A, 11 * S - 1));
		// ровно срок — уже пересчёт
		assertNull(c.get(A, 11 * S));
		assertNull(c.get(B, 10 * S));
		// после пересчёта — снова живёт срок, от начала новой проверки
		assertTrue(check(c, A, "a2", 11 * S));
		assertEquals("a2", c.get(A, 11 * S + S / 2));
	}

	@Test
	void playerResetTouchesOnlyThatPlayer() {
		AxiomPermCache<String> c = new AxiomPermCache<>(S);
		check(c, A, "a", 0);
		check(c, B, "b", 0);
		c.invalidate(A, 1);
		assertNull(c.get(A, 2));
		assertEquals(-1, c.ageNanos(A, 2));
		assertEquals("b", c.get(B, 2));
		// новая проверка после сброса кладётся
		assertTrue(check(c, A, "a'", 3));
		assertEquals("a'", c.get(A, 4));
	}

	@Test
	void checkStartedBeforePlayerResetIsDropped() {
		AxiomPermCache<String> c = new AxiomPermCache<>(S);
		long seq = c.begin(); // проверка началась
		c.invalidate(A, 1); // пришло событие LuckPerms
		assertFalse(c.put(A, "старые права", seq, 0)); // проверка закончилась — её результат уже не в счёт
		assertNull(c.get(A, 2));
		// сброс другого игрока проверку A не трогает
		long seqA = c.begin();
		c.invalidate(B, 3);
		assertTrue(c.put(A, "a", seqA, 3));
		assertEquals("a", c.get(A, 4));
	}

	@Test
	void resetAllDropsEveryoneAndInFlightChecks() {
		AxiomPermCache<String> c = new AxiomPermCache<>(S);
		check(c, A, "a", 0);
		long seqB = c.begin();
		c.invalidateAll();
		assertNull(c.get(A, 1));
		assertFalse(c.put(B, "b", seqB, 0));
		assertNull(c.get(B, 1));
		assertTrue(check(c, B, "b'", 2));
		assertEquals("b'", c.get(B, 3));
	}

	@Test
	void forgetAndPrune() {
		AxiomPermCache<String> c = new AxiomPermCache<>(S);
		check(c, A, "a", 0);
		check(c, B, "b", 5 * S);
		c.forget(A);
		assertNull(c.get(A, 1));
		assertEquals(1, c.size());
		c.invalidate(A, 5 * S); // метка сброса игрока не в сети
		assertEquals(2, c.size());
		assertEquals(0, c.prune(7 * S)); // два срока ещё не прошли
		assertEquals(2, c.prune(7 * S + 1));
		assertEquals(0, c.size());
	}

	@Test
	void sameValueObjectIsReturned() {
		AxiomPermCache<Object> c = new AxiomPermCache<>(S);
		Object v = new Object();
		c.put(A, v, c.begin(), 0);
		assertSame(v, c.get(A, 1));
	}

	/** Сбросы из чужого потока посреди потока проверок: после последнего сброса старый результат не всплывает. */
	@Test
	void concurrentResetsNeverResurrectOldResult() throws Exception {
		AxiomPermCache<Integer> c = new AxiomPermCache<>(1000 * S);
		AtomicBoolean stop = new AtomicBoolean();
		// «версия прав» игрока: меняется перед каждым сбросом, проверка читает её в начале
		int[] version = {0};
		CountDownLatch started = new CountDownLatch(1);
		List<Throwable> errors = new ArrayList<>();
		Thread checker = new Thread(() -> {
			try {
				started.countDown();
				while (!stop.get()) {
					long seq = c.begin();
					int v;
					synchronized (version) {
						v = version[0];
					}
					c.put(A, v, seq, 0);
				}
			} catch (Throwable t) {
				synchronized (errors) {
					errors.add(t);
				}
			}
		});
		checker.start();
		started.await();
		for (int i = 1; i <= 20_000; i++) {
			synchronized (version) {
				version[0] = i;
			}
			if (i % 2 == 0) c.invalidate(A, 0);
			else c.invalidateAll();
			Integer got = c.get(A, 1);
			// сразу после сброса в кэше может быть только результат, начатый уже после смены версии
			if (got != null) assertEquals(i, got.intValue(), "после сброса " + i + " в кэше старая версия");
		}
		stop.set(true);
		checker.join();
		assertTrue(errors.isEmpty(), errors.toString());
	}
}
