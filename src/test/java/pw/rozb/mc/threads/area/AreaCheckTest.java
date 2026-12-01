package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaCheckTest {
	@AfterEach
	void reset() {
		AreaCheck.resetTotals();
	}

	/** Сущность для счёта тиков: сравнение по ссылке, как у настоящих. */
	private record Mob(String name) {
		@Override
		public boolean equals(Object o) {
			return this == o;
		}

		@Override
		public int hashCode() {
			return System.identityHashCode(this);
		}
	}

	@Test
	void everyLaidOutEntityTickedOnce() {
		Mob a = new Mob("a"), b = new Mob("b"), c = new Mob("c");
		AreaCheck.Ticks<Mob> t = new AreaCheck.Ticks<>();
		AtomicInteger real = new AtomicInteger();
		Consumer<Mob> tick = t.wrap(m -> real.incrementAndGet());
		tick.accept(a);
		tick.accept(b);
		tick.accept(c);
		AreaCheck out = new AreaCheck("тест");
		t.check(List.of(List.of(a, b), List.of(c)), out, Mob::name);
		assertEquals(3, real.get(), "обёртка зовёт исходный обработчик");
		assertEquals(0, out.violations(), out.kinds().toString());
		assertEquals(3, out.objects());
	}

	@Test
	void doubleTickSkipAndStrangerAreCaught() {
		Mob a = new Mob("a"), b = new Mob("b"), c = new Mob("c"), x = new Mob("x");
		AreaCheck.Ticks<Mob> t = new AreaCheck.Ticks<>();
		Consumer<Mob> tick = t.wrap(m -> { });
		tick.accept(a);
		tick.accept(a);
		tick.accept(x);
		tick.accept(c);
		AreaCheck out = new AreaCheck("тест");
		// b не тикнула, a — дважды, x не было в раскладке, c разложена дважды (и в области, и на главном)
		t.check(List.of(List.of(a, b, c), List.of(c)), out, Mob::name);
		Map<String, Long> k = out.kinds();
		assertEquals(1L, k.get("сущность тикнула дважды за тик"));
		assertEquals(1L, k.get("сущность из раскладки не тикнула"));
		assertEquals(1L, k.get("тикнула сущность не из раскладки"));
		assertEquals(1L, k.get("сущность разложена дважды"));
		assertEquals(4, out.violations());
		assertTrue(out.examples().stream().anyMatch(s -> s.contains("(a)")), out.examples().toString());
	}

	@Test
	void ticksFromManyThreads() throws Exception {
		List<Mob> all = new ArrayList<>();
		for (int i = 0; i < 4000; i++) all.add(new Mob("m" + i));
		AreaCheck.Ticks<Mob> t = new AreaCheck.Ticks<>();
		Consumer<Mob> tick = t.wrap(m -> { });
		List<Thread> threads = new ArrayList<>();
		for (int k = 0; k < 4; k++) {
			List<Mob> part = all.subList(k * 1000, (k + 1) * 1000);
			Thread th = new Thread(() -> part.forEach(tick));
			threads.add(th);
			th.start();
		}
		for (Thread th : threads) th.join();
		AreaCheck out = new AreaCheck("тест");
		t.check(List.of(all.subList(0, 2000), all.subList(2000, 4000)), out, Mob::name);
		assertEquals(0, out.violations(), out.kinds().toString());
	}

	@Test
	void headIsLeastSeesBrokenQueue() {
		Comparator<Integer> order = Comparator.naturalOrder();
		assertTrue(AreaCheck.headIsLeast(1, List.of(5, 3, 9, 1, 7), order));
		assertTrue(AreaCheck.headIsLeast(1, List.of(1), order));
		// голова не наименьшая — очередь испорчена (как при записи без защиты из двух потоков)
		assertFalse(AreaCheck.headIsLeast(3, List.of(5, 3, 9, 1, 7), order));
	}

	@Test
	void tickets() {
		assertNull(AreaCheck.tickets(0, 1));
		assertNull(AreaCheck.tickets(1, 1));
		assertEquals("у POI свободных мест меньше нуля", AreaCheck.tickets(-1, 1));
		assertEquals("у POI свободных мест больше предела типа", AreaCheck.tickets(2, 1));
	}

	@Test
	void examplesAreCappedButKindsCountAll() {
		AreaCheck c = new AreaCheck("тест");
		for (int i = 0; i < 20; i++) c.add("вид", "пример " + i);
		assertEquals(20, c.violations());
		assertEquals(5, c.examples().size());
	}

	@Test
	void totalsAndLine() {
		assertNull(AreaCheck.line());
		AreaCheck ok = new AreaCheck("overworld, тик чанков");
		ok.counted("POI", 100);
		AreaCheck.account(ok);
		AreaCheck bad = new AreaCheck("overworld, тик сущностей");
		bad.counted("POI", 50);
		bad.add("сущность тикнула дважды за тик", "cow#1");
		AreaCheck.account(bad);
		assertEquals(2, AreaCheck.checks());
		assertEquals(150, AreaCheck.checkedObjects());
		assertEquals(1, AreaCheck.totalViolations());
		String line = AreaCheck.line();
		assertTrue(line.startsWith("Инварианты фазы областей (strict): проверок 2, сверено объектов 150 (POI 150), нарушений 1"), line);
		assertTrue(line.contains("overworld, тик сущностей"), line);
	}
}
