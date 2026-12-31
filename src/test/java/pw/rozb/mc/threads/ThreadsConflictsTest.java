package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThreadsConflictsTest {
	/** Всё, что умеет снять конфликт, включено. */
	private static ThreadsConfig allOn() {
		ThreadsConfig f = ThreadsConfig.defaults();
		return new ThreadsConfig(new ThreadsConfig.Stages(new ThreadsConfig.Cheap(true, true), true, true, false),
			f.areaSizeChunks(), f.poolThreads(), f.violationMode(), f.createStateCachePeriodTicks(), f.mainThreadEntities(),
			f.markedMods(), f.trackerMode(), true, true, true, true, false, f.fixes(), new ThreadsConfig.Autosave(true, 30),
			f.debugReport());
	}

	@Test
	void usualModsChangeNothing() {
		ThreadsConfig c = allOn();
		// набор живого сервера (Async с 2026-11-27 на нём нет)
		Set<String> live = Set.of("lithium", "c2me", "vmp", "servercore", "carpet", "fabric-api");
		ThreadsConflicts.Result r = ThreadsConflicts.apply(c, live::contains);
		assertSame(c, r.config());
		assertTrue(r.notes().isEmpty());
	}

	@Test
	void fabroliaTurnsOffTickParts() {
		ThreadsConflicts.Result r = ThreadsConflicts.apply(allOn(), "fabrolia"::equals);
		ThreadsConfig c = r.config();
		assertFalse(c.stages().tracker());
		assertFalse(c.stages().cheap().createStateCache());
		assertTrue(c.stages().cheap().axiomPermCache());
		assertFalse(c.autosave().spread());
		assertFalse(c.autosave().asyncFiles());
		assertEquals(30, c.autosave().spreadSeconds());
		// этап 2 решает AreaAsyncGuard (причина — в AreaGate), здесь он не меняется
		assertTrue(c.stages().entities());
		assertEquals(3, r.notes().size(), r.notes().toString());
		assertTrue(r.notes().stream().allMatch(n -> n.contains("Fabrolia")), r.notes().toString());
		// прочее не тронуто
		assertTrue(c.trackerPool());
		assertTrue(c.areaChunkCache());
		assertEquals(allOn().fixes(), c.fixes());
	}

	@Test
	void perPlayerSpawnsKeepsStage2AndStateCache() {
		ThreadsConflicts.Result r = ThreadsConflicts.apply(allOn(), "perplayerspawns"::equals);
		assertTrue(r.config().stages().cheap().createStateCache());
		assertTrue(r.config().stages().tracker());
		assertTrue(r.config().stages().entities());
		assertTrue(r.config().autosave().spread());
		assertTrue(r.notes().isEmpty());
		assertNull(ThreadsConflicts.entities("perplayerspawns"::equals));
	}

	@Test
	void offPartsGiveNoNotes() {
		// в конфиге и так выключено — строк нет, конфиг тот же
		ThreadsConfig off = TestConfigs.allOff();
		ThreadsConflicts.Result r = ThreadsConflicts.apply(off, id -> true);
		assertSame(off, r.config());
		assertTrue(r.notes().isEmpty());
	}

	@Test
	void defaultsOnForeignServerStillStepAside() {
		// умолчания включают этапы 1 и 2 : при несовместимом моде они всё равно снимаются, сервер стартует
		ThreadsConfig d = ThreadsConfig.defaults();
		ThreadsConflicts.Result r = ThreadsConflicts.apply(d, "fabrolia"::equals);
		assertFalse(r.config().stages().tracker());
		assertFalse(r.config().stages().cheap().createStateCache());
		assertFalse(r.config().autosave().spread());
		assertEquals(3, r.notes().size(), r.notes().toString());
		for (String id : new String[] {"async", "fabrolia", "moonrise"}) {
			assertTrue(AreaAsyncGuard.conflict(d.stages().entities(), id::equals) != null, id);
		}
		assertNull(AreaAsyncGuard.conflict(d.stages().entities(), "perplayerspawns"::equals));
		// с Async снимаются этап 2 (AreaAsyncGuard) и фаза трекера , остальное — как в умолчаниях
		ThreadsConflicts.Result a = ThreadsConflicts.apply(d, "async"::equals);
		assertFalse(a.config().stages().tracker());
		assertTrue(a.config().stages().cheap().createStateCache());
		assertTrue(a.config().autosave().spread());
		assertTrue(a.config().autosave().asyncFiles());
		assertEquals(1, a.notes().size(), a.notes().toString());

		// с D2Save выключается только asyncFiles, а растяжка spread остаётся включённой
		ThreadsConflicts.Result d2 = ThreadsConflicts.apply(d, "d2save"::equals);
		assertTrue(d2.config().autosave().spread());
		assertFalse(d2.config().autosave().asyncFiles());
		assertEquals(1, d2.notes().size(), d2.notes().toString());
		assertTrue(d2.notes().get(0).contains("D2Save"));

		// с rozb_playersave выключается только asyncFiles, а растяжка spread остаётся включённой
		ThreadsConflicts.Result rps = ThreadsConflicts.apply(d, "rozb_playersave"::equals);
		assertTrue(rps.config().autosave().spread());
		assertFalse(rps.config().autosave().asyncFiles());
		assertEquals(1, rps.notes().size(), rps.notes().toString());
		assertTrue(rps.notes().get(0).contains("rozb-playersave"));
	}

	@Test
	void verboseLogsSurvivesConflictStripping() {
		// подробный лог включён: снятие конфликта не должно его сбрасывать
		ThreadsConfig f = ThreadsConfig.defaults();
		ThreadsConfig c = new ThreadsConfig(new ThreadsConfig.Stages(new ThreadsConfig.Cheap(true, true), true, true, false),
			f.areaSizeChunks(), f.poolThreads(), f.violationMode(), f.createStateCachePeriodTicks(), f.mainThreadEntities(),
			f.markedMods(), f.trackerMode(), true, true, true, true, false, false, f.fixes(), new ThreadsConfig.Autosave(true, 30),
			f.debugReport(), false, true);
		assertTrue(c.verboseLogs());
		ThreadsConflicts.Result fab = ThreadsConflicts.apply(c, "fabrolia"::equals);
		assertFalse(fab.notes().isEmpty());
		assertTrue(fab.config().verboseLogs());
		ThreadsConflicts.Result d2 = ThreadsConflicts.apply(c, "d2save"::equals);
		assertFalse(d2.notes().isEmpty());
		assertTrue(d2.config().verboseLogs());
	}

	@Test
	void entitiesReason() {
		assertNull(ThreadsConflicts.entities(id -> false));
		assertTrue(ThreadsConflicts.entities("moonrise"::equals).contains("Moonrise"));
		assertNull(ThreadsConflicts.entities("perplayerspawns"::equals));
	}
}
