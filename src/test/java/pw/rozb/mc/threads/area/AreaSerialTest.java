package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaSerialTest {
	/** Подобие чужого мода: статические счётчики разных видов. */
	static final class Foreign {
		public static boolean flag;
		public static int requested;
		private static final Map<String, String> trackers = new HashMap<>();
		private static int startTime;
		boolean notStatic;

		public static boolean tracking() {
			return startTime != 0;
		}

		private Foreign() {
		}
	}

	private static final String FOREIGN = Foreign.class.getName();
	private static final ClassLoader LOADER = AreaSerialTest.class.getClassLoader();

	@AfterEach
	void reset() {
		Foreign.flag = false;
		Foreign.requested = 0;
		Foreign.trackers.clear();
		Foreign.startTime = 0;
		System.clearProperty(AreaSerial.PROPERTY);
		AreaSerial.listener(null);
		AreaSerial.checks(List.of(), List.of());
	}

	@Test
	void membersOfEveryKindAreRead() {
		List<String> missing = new ArrayList<>();
		List<AreaSerial.Check> checks = AreaSerial.members(LOADER, new String[][] {
			{FOREIGN, "flag", "правило"},
			{FOREIGN, "requested", "/profile"},
			{FOREIGN, "trackers", "/track"},
			{FOREIGN, "tracking", "/spawn tracking"},
		}, missing);
		assertTrue(missing.isEmpty());
		assertEquals(4, checks.size());
		for (AreaSerial.Check c : checks) assertFalse(c.active(), c.name());
		Foreign.flag = true;
		Foreign.requested = 100;
		Foreign.trackers.put("zombie", "x");
		Foreign.startTime = 5;
		for (AreaSerial.Check c : checks) assertTrue(c.active(), c.name());
	}

	@Test
	void missingClassOrMemberIsReportedNotThrown() {
		List<String> missing = new ArrayList<>();
		List<AreaSerial.Check> checks = AreaSerial.members(LOADER, new String[][] {
			{"no.such.mod.Counter", "flag", "нет класса"},
			{FOREIGN, "renamed", "нет члена"},
			{FOREIGN, "notStatic", "не статический"},
			{FOREIGN, "flag", "есть"},
		}, missing);
		assertEquals(List.of("нет класса", "нет члена", "не статический"), missing);
		assertEquals(1, checks.size());
		assertEquals("есть", checks.get(0).name());
	}

	@Test
	void reasonListsActiveCountersAndClears() {
		List<String> missing = new ArrayList<>();
		AreaSerial.checks(AreaSerial.members(LOADER, new String[][] {
			{FOREIGN, "tracking", "/spawn tracking"},
			{FOREIGN, "flag", "правило hopperCounters"},
			{FOREIGN, "gone", "/lifetime"},
		}, missing), missing);
		assertFalse(AreaSerial.now());
		assertNull(AreaSerial.reason());
		assertEquals(List.of("/lifetime"), AreaSerial.unread());
		Foreign.startTime = 1;
		assertTrue(AreaSerial.now());
		assertEquals("/spawn tracking", AreaSerial.reason());
		Foreign.flag = true;
		assertTrue(AreaSerial.now());
		assertEquals("/spawn tracking, правило hopperCounters", AreaSerial.reason());
		Foreign.startTime = 0;
		Foreign.flag = false;
		assertFalse(AreaSerial.now());
		assertNull(AreaSerial.reason());
	}

	@Test
	void listenerNotifiedOnTransitionsOnly() {
		List<String> missing = new ArrayList<>();
		AreaSerial.checks(AreaSerial.members(LOADER, new String[][] {
			{FOREIGN, "tracking", "/spawn tracking"},
			{FOREIGN, "flag", "правило hopperCounters"},
		}, missing), missing);
		List<String> events = new ArrayList<>();
		AreaSerial.listener((prev, why) -> events.add(prev + " -> " + why));

		assertFalse(AreaSerial.now());
		assertFalse(AreaSerial.now());
		assertTrue(events.isEmpty());

		Foreign.startTime = 1;
		assertTrue(AreaSerial.now());
		assertTrue(AreaSerial.now());
		assertEquals(List.of("null -> /spawn tracking"), events);

		Foreign.flag = true;
		assertTrue(AreaSerial.now());
		assertEquals(List.of(
			"null -> /spawn tracking",
			"/spawn tracking -> /spawn tracking, правило hopperCounters"
		), events);

		Foreign.startTime = 0;
		Foreign.flag = false;
		assertFalse(AreaSerial.now());
		assertFalse(AreaSerial.now());
		assertEquals(List.of(
			"null -> /spawn tracking",
			"/spawn tracking -> /spawn tracking, правило hopperCounters",
			"/spawn tracking, правило hopperCounters -> null"
		), events);
	}

	@Test
	void areaCarpetExcludesMainThreadOnlyTisLoggers() {
		List<String> members = new ArrayList<>();
		List<String> names = new ArrayList<>();
		for (String[] row : AreaCarpet.TIS) {
			members.add(row[1]);
			names.add(row[2]);
		}
		assertFalse(members.contains("__mobcapsLocal"));
		assertFalse(members.contains("__phantom"));
		assertFalse(members.contains("__wanderingTrader"));
		assertTrue(members.contains("isActivated"));
		assertTrue(names.contains("/lifetime"));
		assertTrue(members.contains("isLoggerActivated"));
		assertTrue(names.contains("microTiming"));
		assertTrue(members.contains("__damage"));
		assertTrue(names.contains("/log damage"));
	}

	@Test
	void jvmPropertyForcesSerial() {
		assertFalse(AreaSerial.now());
		System.setProperty(AreaSerial.PROPERTY, "true");
		assertTrue(AreaSerial.now());
		assertNotNull(AreaSerial.reason());
	}

	@Test
	void carpetTakesPriorityWithoutPollingTwiceOrLosingDebugReason() {
		AtomicInteger calls = new AtomicInteger();
		AreaSerial.checks(List.of(new AreaSerial.Check() {
			@Override
			public String name() {
				return "/log explosions";
			}

			@Override
			public boolean active() {
				calls.incrementAndGet();
				return Foreign.flag;
			}
		}), List.of("/lifetime"));
		List<String> events = new ArrayList<>();
		AreaSerial.listener((prev, why) -> events.add(prev + " -> " + why));
		String debug = "свойство JVM " + AreaSerial.PROPERTY;

		assertEquals(AreaSerial.Mode.PARALLEL, AreaSerial.poll());
		System.setProperty(AreaSerial.PROPERTY, "true");
		assertEquals(AreaSerial.Mode.SERIAL_WORKER, AreaSerial.poll());
		assertTrue(AreaSerial.now());
		Foreign.flag = true;
		assertEquals(AreaSerial.Mode.MAIN_FIFO, AreaSerial.poll());
		assertTrue(AreaSerial.now());
		assertEquals(debug + ", /log explosions", AreaSerial.reason());
		Foreign.flag = false;
		assertEquals(AreaSerial.Mode.SERIAL_WORKER, AreaSerial.poll());
		System.clearProperty(AreaSerial.PROPERTY);
		Foreign.flag = true;
		assertEquals(AreaSerial.Mode.MAIN_FIFO, AreaSerial.poll());
		assertTrue(AreaSerial.now());
		Foreign.flag = false;
		assertFalse(AreaSerial.now());
		assertNull(AreaSerial.reason());
		assertEquals(9, calls.get());
		assertEquals(List.of("/lifetime"), AreaSerial.unread());
		assertEquals(List.of("null -> " + debug, debug + " -> " + debug + ", /log explosions",
			debug + ", /log explosions -> " + debug, debug + " -> /log explosions", "/log explosions -> null"), events);
	}

	@Test
	void serialPhaseRunsOneAreaAtATime() {
		AreaPhase phase = new AreaPhase(4, "t-serial-");
		try {
			// области далеко друг от друга: без режима их взяли бы все четыре потока
			long[] areas = new long[24];
			for (int i = 0; i < areas.length; i++) areas[i] = AreaGrid.key(i * 5, 0);
			AtomicInteger inside = new AtomicInteger(), worst = new AtomicInteger(), done = new AtomicInteger();
			AreaPhase.Work work = a -> {
				worst.accumulateAndGet(inside.incrementAndGet(), Math::max);
				Thread.sleep(2);
				inside.decrementAndGet();
				done.incrementAndGet();
			};
			AreaPhase.Pump noPump = r -> {
				throw new AssertionError("точки безопасности не ждали");
			};
			phase.serial(true);
			AreaPhase.Result r = phase.run(areas, work, noPump, 10_000_000_000L);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome());
			assertEquals(areas.length, done.get());
			assertEquals(1, worst.get());
			assertEquals(1, r.maxParallel());
			// и обратно пулом
			phase.serial(false);
			worst.set(0);
			r = phase.run(areas, work, noPump, 10_000_000_000L);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome());
			assertTrue(worst.get() > 1, "после выключения режима области снова идут одновременно");
		} finally {
			phase.close();
		}
	}

	@Test
	void serialPhaseStillServesSafepoints() {
		AreaPhase phase = new AreaPhase(3, "t-serial-");
		try {
			long[] areas = new long[8];
			for (int i = 0; i < areas.length; i++) areas[i] = AreaGrid.key(i * 5, 0);
			phase.serial(true);
			AreaPhase.Result r = phase.run(areas, a -> assertEquals("ответ", phase.safepoint("вопрос")), reqs -> {
				for (AreaPhase.Request q : reqs) q.result = "ответ";
			}, 10_000_000_000L);
			assertEquals(AreaPhase.Outcome.DONE, r.outcome());
			assertEquals(8, r.requests());
			assertEquals(8, r.safepoints());
			assertEquals(1, r.maxParallel());
		} finally {
			phase.close();
		}
	}
}
