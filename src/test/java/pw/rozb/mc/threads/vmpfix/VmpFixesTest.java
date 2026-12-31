package pw.rozb.mc.threads.vmpfix;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pw.rozb.mc.threads.ThreadsConfig;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VmpFixesTest {
	private static final String MIXIN = "pw.rozb.mc.threads.mixin.vmpfix.VmpGhostViewersMixin";

	@AfterEach
	void reset() {
		VmpFixes.resetForTest();
	}

	@Test
	void mixinOnlyWithSwitchAndVmp() {
		ThreadsConfig.Fixes on = new ThreadsConfig.Fixes(true, false);
		assertFalse(VmpFixes.apply(ThreadsConfig.Fixes.NONE, MIXIN, true));
		assertEquals(VmpFixes.Mark.OFF, VmpFixes.ghostViewersMark());
		assertFalse(VmpFixes.apply(on, MIXIN, false));
		assertEquals(VmpFixes.Mark.ABSENT, VmpFixes.ghostViewersMark());
		assertTrue(VmpFixes.apply(on, MIXIN, true));
		assertEquals(VmpFixes.Mark.PENDING, VmpFixes.ghostViewersMark());
		VmpFixes.ghostViewersApplied(true);
		// второй миксин пакета (аксессор) отметку «применился» не сбрасывает
		assertTrue(VmpFixes.apply(on, "pw.rozb.mc.threads.mixin.vmpfix.VmpFixTrackedAccess", true));
		assertEquals(VmpFixes.Mark.APPLIED, VmpFixes.ghostViewersMark());
	}

	@Test
	void farSyncMixinsOwnSwitch() {
		String far = "pw.rozb.mc.threads.mixin.vmpfix.VmpFarSyncMixin";
		String access = "pw.rozb.mc.threads.mixin.vmpfix.VmpFixTrackedAccess";
		ThreadsConfig.Fixes farOnly = new ThreadsConfig.Fixes(false, true);
		// выключено — ни миксина, ни аксессора, фаза не проверяет
		assertFalse(VmpFixes.apply(ThreadsConfig.Fixes.NONE, far, true));
		assertFalse(VmpFixes.apply(ThreadsConfig.Fixes.NONE, access, true));
		assertFalse(VmpFixes.farSyncOn());
		assertEquals(VmpFixes.Mark.OFF, VmpFixes.farSyncMark());
		// без VMP — не нужно
		assertFalse(VmpFixes.apply(farOnly, far, false));
		assertEquals(VmpFixes.Mark.ABSENT, VmpFixes.farSyncMark());
		assertFalse(VmpFixes.farSyncOn());
		// только vmpFarSync: его миксин и аксессор — да, миксин vmpGhostViewers — нет
		assertTrue(VmpFixes.apply(farOnly, far, true));
		assertEquals(VmpFixes.Mark.PENDING, VmpFixes.farSyncMark());
		assertTrue(VmpFixes.farSyncOn());
		assertTrue(VmpFixes.apply(farOnly, access, true));
		assertFalse(VmpFixes.apply(farOnly, MIXIN, true));
		assertEquals(VmpFixes.Mark.OFF, VmpFixes.ghostViewersMark());
		VmpFixes.farSyncApplied(true);
		assertTrue(VmpFixes.apply(farOnly, access, true));
		assertEquals(VmpFixes.Mark.APPLIED, VmpFixes.farSyncMark());
		// только vmpGhostViewers: миксин vmpFarSync не ставится, фаза не проверяет
		ThreadsConfig.Fixes ghostOnly = new ThreadsConfig.Fixes(true, false);
		assertFalse(VmpFixes.apply(ghostOnly, far, true));
		assertTrue(VmpFixes.apply(ghostOnly, access, true));
		assertFalse(VmpFixes.farSyncOn());
	}

	@Test
	void positionStaleAtVanillaTolerance() {
		// порог ServerEntity.sendChanges: квадрат сдвига >= 7.6293945E-6F (около 2,8 мм)
		assertFalse(VmpFixes.positionStale(0, 0, 0));
		assertFalse(VmpFixes.positionStale(0.002, 0, 0));
		assertTrue(VmpFixes.positionStale(0.003, 0, 0));
		assertTrue(VmpFixes.positionStale(0, -0.003, 0));
		assertTrue(VmpFixes.positionStale(0.002, 0.0, 0.002));
		assertTrue(VmpFixes.positionStale(0.00277, 0, 0));
		assertFalse(VmpFixes.positionStale(0.00276, 0, 0));
		assertTrue(VmpFixes.positionStale(22, 0, 0)); // телепорт челнока
	}

	@Test
	void farTicksCounted() {
		VmpFixes.farTicked();
		VmpFixes.farTicked();
		assertEquals(2, VmpFixes.snapshot().farTicks());
	}

	@Test
	void countsDepartures() {
		VmpFixes.departed(0);
		VmpFixes.departed(3);
		VmpFixes.departed(7);
		VmpFixes.Snapshot s = VmpFixes.snapshot();
		assertEquals(3, s.departures());
		assertEquals(10, s.ghostPairs());
		assertEquals(7, s.maxPerDeparture());
	}

	@Test
	void configReadOnceAndDefaultsAsMod(@TempDir Path dir) throws Exception {
		Path f = dir.resolve("config.json");
		// нет файла или он кривой — умолчания мода, как у самого мода: vmpGhostViewers включён, vmpFarSync выключен
		assertEquals(ThreadsConfig.defaults().fixes(), VmpFixes.read(f));
		assertTrue(VmpFixes.read(f).vmpGhostViewers());
		assertFalse(VmpFixes.read(f).vmpFarSync());
		Files.writeString(f, "{ сломано");
		assertEquals(ThreadsConfig.defaults().fixes(), VmpFixes.read(f));
		Files.writeString(f, "{\"fixes\":{\"vmpGhostViewers\":false}}");
		assertFalse(VmpFixes.load(f).vmpGhostViewers());
		Files.writeString(f, "{\"fixes\":{\"vmpGhostViewers\":true}}");
		assertFalse(VmpFixes.load(f).vmpGhostViewers()); // загрузчик миксинов читает один раз
	}

	@Test
	void statsOnlyTurnsFixesOff(@TempDir Path dir) throws Exception {
		// режим «только статистика»: исправления VMP не ставятся и при VMP, и при явно включённых ключах
		Path f = dir.resolve("config.json");
		Files.writeString(f, "{\"statsOnly\":true,\"fixes\":{\"vmpGhostViewers\":true,\"vmpFarSync\":true}}");
		ThreadsConfig.Fixes c = VmpFixes.read(f);
		assertEquals(ThreadsConfig.Fixes.NONE, c);
		assertEquals(ThreadsConfig.load(f).config().fixes(), c);
		for (String m : new String[] {"VmpGhostViewersMixin", "VmpFarSyncMixin", "VmpFixTrackedAccess", "VmpTicketLevelsMixin"}) {
			assertFalse(VmpFixes.apply(c, "pw.rozb.mc.threads.mixin.vmpfix." + m, true, true), m);
		}
		assertFalse(VmpFixes.farSyncOn());
		assertFalse(VmpFixes.ticketLevelsOn());
	}

	@Test
	void ticketLevelsRequiresBothVmpAndC2me() {
		String m = "pw.rozb.mc.threads.mixin.vmpfix.VmpTicketLevelsMixin";
		ThreadsConfig.Fixes on = new ThreadsConfig.Fixes(false, false, true);
		assertFalse(VmpFixes.apply(ThreadsConfig.Fixes.NONE, m, true, true));
		assertEquals(VmpFixes.Mark.OFF, VmpFixes.ticketLevelsMark());
		assertFalse(VmpFixes.apply(on, m, true, false));
		assertEquals(VmpFixes.Mark.ABSENT, VmpFixes.ticketLevelsMark());
		assertFalse(VmpFixes.apply(on, m, false, true));
		assertEquals(VmpFixes.Mark.ABSENT, VmpFixes.ticketLevelsMark());
		assertTrue(VmpFixes.apply(on, m, true, true));
		assertEquals(VmpFixes.Mark.PENDING, VmpFixes.ticketLevelsMark());
		assertTrue(VmpFixes.ticketLevelsOn());
		VmpFixes.ticketLevelsApplied(VmpFixes.Mark.APPLIED, "ok");
		VmpFixes.ticketChecked(true);
		VmpFixes.ticketChecked(false);
		VmpFixes.ticketChecked(true);
		var snap = VmpFixes.snapshot();
		assertEquals(VmpFixes.Mark.APPLIED, snap.ticketLevels());
		assertEquals(3, snap.ticketChecks());
		assertEquals(2, snap.ticketSkips());
	}
}
