package pw.rozb.mc.threads.dryrun;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncLoadStatsTest {
	private static final int E = DryRunCategory.ENTITY.ordinal();
	private static final int EM = DryRunCategory.ENTITY_MAIN.ordinal();
	private static final int CH = DryRunCategory.CHUNK.ordinal();
	private static final int SP = DryRunCategory.SPAWN.ordinal();
	private static final int BT = DryRunCategory.BLOCK_TICK.ordinal();
	private static final List<String> STACK = List.of("Level.getChunk", "Level.getBlockState", "Mob.checkSpawnObstruction",
		"NaturalSpawner.spawnCategoryForPosition");

	@AfterEach
	void detach() {
		SyncLoadProbe.detach();
	}

	private static void ev(SyncLoadStats s, boolean main, boolean load, int ctx, int out, long ns, int fx, int fz, int tx, int tz) {
		s.event(main, load, SyncLoadStats.ST_FULL, ctx, out, out == SyncLoadStats.OUT_WAIT, ns, true, fx, fz, tx, tz, null);
	}

	@Test
	void safetyPointsAreLoadTrueSlowInStage2AreaContextsOnMain() {
		SyncLoadStats s = new SyncLoadStats();
		ev(s, true, true, E, SyncLoadStats.OUT_TICKET, 2_000_000, 0, 0, 1, 0);      // точка
		ev(s, true, true, CH, SyncLoadStats.OUT_WAIT, 1_000_000, 0, 0, 0, 2);       // точка
		ev(s, true, true, SP, SyncLoadStats.OUT_WAIT, 500_000, 0, 0, 0, 1);         // точка
		ev(s, true, true, EM, SyncLoadStats.OUT_TICKET, 3_000_000, 0, 0, 5, 5);     // главный поток и на этапе 2
		ev(s, true, true, BT, SyncLoadStats.OUT_TICKET, 3_000_000, 0, 0, 5, 5);     // блоки — после барьера
		ev(s, true, false, E, SyncLoadStats.OUT_NULL, 0, 0, 0, 9, 9);               // load=false — не точка
		ev(s, false, true, E, SyncLoadStats.OUT_OFF_MISS, -1, 0, 0, 1, 1);          // чужой поток — отдельно
		s.event(true, true, SyncLoadStats.ST_FULL, SyncLoadStats.CTX_NESTED, SyncLoadStats.OUT_TICKET, false, 7_000_000, false,
			0, 0, 0, 0, null);                                                       // вложенная — ни туда, ни туда
		s.endTick(100, 5);
		s.endTick(50, 0);
		SyncLoadStats.Result r = s.result();
		assertEquals(2, r.ticks());
		assertEquals(1.5, r.safety().mean(), 1e-9);
		assertEquals(3, r.safety().max(), 1e-9);
		assertEquals(0.5, r.safety().nonZeroShare(), 1e-9);
		assertEquals(2.5, r.loadMain().mean(), 1e-9, "5 медленных load=true главного потока без вложенной");
		assertEquals(0.5, r.nullMain().mean(), 1e-9);
		assertEquals(0.5, r.offLoad().mean(), 1e-9);
		assertEquals(75, r.mainCalls().mean(), 1e-9);
		assertEquals(3.5 / 2, r.safetyMs().mean(), 1e-9, "время точек за тик: 3,5 мс в первом, 0 во втором");
		assertEquals(3, r.safetyDur().n());
		assertEquals(2.0, r.safetyDur().max(), 1e-9);
		assertEquals(1.0, r.safetyDur().median(), 1e-9);
		assertEquals(5, r.loadDur().n());
		assertEquals(1, r.total(true, SyncLoadStats.OUT_OFF_MISS));
		assertEquals(4, r.total(true, SyncLoadStats.OUT_TICKET));
	}

	@Test
	void rowsCarryBlockedMeanAndMax() {
		SyncLoadStats s = new SyncLoadStats();
		ev(s, true, true, E, SyncLoadStats.OUT_WAIT, 1_000_000, 0, 0, 0, 0);
		ev(s, true, true, E, SyncLoadStats.OUT_WAIT, 3_000_000, 0, 0, 0, 0);
		s.endTick(0, 0);
		SyncLoadStats.Row row = s.result().rows().get(0);
		assertTrue(row.load());
		assertEquals(E, row.ctx());
		assertEquals(2, row.count());
		assertEquals(2, row.blocked());
		assertEquals(2.0, row.meanMs(), 1e-9);
		assertEquals(3.0, row.maxMs(), 1e-9);
	}

	@Test
	void distanceBucketsAndLockFit() {
		assertEquals(0, SyncLoadStats.distBucket(0));
		assertEquals(4, SyncLoadStats.distBucket(4));
		assertEquals(5, SyncLoadStats.distBucket(5));
		assertEquals(5, SyncLoadStats.distBucket(8));
		assertEquals(6, SyncLoadStats.distBucket(9));
		assertEquals(8, SyncLoadStats.distBucket(1000));
		// область 8: чанк 7 — область 0, чанк 16 — область 2 (две области в сторону) — не влезает; 15 — область 1 — влезает
		assertTrue(SyncLoadStats.inLock(7, 0, 15, 0, 8));
		assertFalse(SyncLoadStats.inLock(7, 0, 16, 0, 8));
		assertTrue(SyncLoadStats.inLock(0, 0, -8, -8, 8), "отрицательные координаты — floorDiv");
		assertFalse(SyncLoadStats.inLock(0, 0, -9, 0, 8));
		assertFalse(SyncLoadStats.inLock(0, 0, 8, 0, 4));

		SyncLoadStats s = new SyncLoadStats();
		ev(s, true, true, E, SyncLoadStats.OUT_TICKET, 1, 7, 0, 15, 0);   // d=8, в замке 8, не в замке 4
		ev(s, true, true, E, SyncLoadStats.OUT_TICKET, 1, 0, 0, 0, 0);    // d=0
		ev(s, true, false, E, SyncLoadStats.OUT_NULL, 0, 0, 0, 40, 0);    // load=false в расстояния не идёт
		s.endTick(0, 0);
		SyncLoadStats.Result r = s.result();
		assertEquals(2, r.withPos()[E]);
		assertEquals(1, r.dist()[E][0]);
		assertEquals(1, r.dist()[E][5]);
		assertEquals(2, r.lockFit()[E][0]);
		assertEquals(1, r.lockFit()[E][1]);
	}

	@Test
	void samplingFirstThenEveryNth() {
		SyncLoadStats s = new SyncLoadStats();
		int taken = 0;
		for (int i = 0; i < SyncLoadStats.SAMPLE_FIRST + 100; i++) if (s.wantStack(SyncLoadStats.G_LOAD)) taken++;
		assertEquals(SyncLoadStats.SAMPLE_FIRST + 100 / SyncLoadStats.SAMPLE_EVERY, taken);
		assertTrue(s.wantStack(SyncLoadStats.G_OFF), "у каждой группы свой счёт");
	}

	@Test
	void callerKeySkipsPlumbing() {
		SyncLoadStats.Sample smp = new SyncLoadStats.Sample(true, true, 0, E, 0, false, 1, 1, STACK);
		assertEquals("Mob.checkSpawnObstruction → Level.getBlockState", SyncLoadStats.callerKey(smp));
		SyncLoadStats.Sample direct = new SyncLoadStats.Sample(true, true, 0, E, 0, false, 1, 1,
			List.of("StructureManager.getStructureWithPieceAt", "X.y"));
		assertEquals("StructureManager.getStructureWithPieceAt", SyncLoadStats.callerKey(direct));
	}

	@Test
	void sourcesAggregateSampledStacks() {
		SyncLoadStats s = new SyncLoadStats();
		for (int i = 0; i < 3; i++) {
			s.event(true, true, SyncLoadStats.ST_FULL, SP, SyncLoadStats.OUT_TICKET, false, 1_000_000, true, 0, 0, 1, 1, STACK);
		}
		s.event(true, false, SyncLoadStats.ST_STRUCTURE_STARTS, E, SyncLoadStats.OUT_NULL, false, 0, true, 0, 0, 1, 1,
			List.of("Level.getChunk", "StructureManager.startsForStructure"));
		s.endTick(0, 0);
		SyncLoadStats.Result r = s.result();
		assertEquals(4, r.samples());
		assertEquals("Mob.checkSpawnObstruction → Level.getBlockState", r.safetyCallers().get(0).key());
		assertEquals(3, r.safetyCallers().get(0).samples());
		assertEquals(3.0, r.safetyCallers().get(0).sumMs(), 1e-9);
		assertEquals(1, r.safetyCallers().size(), "load=false в точки безопасности не идёт");
		assertEquals(2, r.callers().size());
		assertEquals(1, r.byStatus()[0][SyncLoadStats.ST_STRUCTURE_STARTS][SyncLoadStats.OUT_NULL]);
	}

	// ---------- зонд главного потока ----------

	private final AtomicLong clock = new AtomicLong(1_000);
	private final DryRunRecorder rec = new DryRunRecorder(clock::get, Runnable::run);

	private SyncLoadStats attach() {
		SyncLoadStats s = new SyncLoadStats();
		DryRunSession session = new DryRunSession("t", 10, 1L << 30, Map.of(), Path.of("."), s);
		assertNull(rec.start(session));
		assertTrue(rec.serverTickStart());
		assertNotNull(SyncLoadProbe.stats);
		return s;
	}

	@Test
	void probeFastPathIsNotAnEvent() {
		SyncLoadStats s = attach();
		SyncLoadProbe.head(1, 2, SyncLoadStats.ST_FULL, true);
		SyncLoadProbe.ret(false);
		SyncLoadProbe.head(1, 2, SyncLoadStats.ST_FULL, false);
		SyncLoadProbe.ret(false);
		assertEquals(-2, SyncLoadProbe.blockEnter(true, true), "уже готовое условие — не ожидание");
		rec.serverTickEnd(1);
		SyncLoadStats.Result r = s.result();
		assertTrue(r.rows().isEmpty());
		assertEquals(2, r.mainCalls().max(), 1e-9);
	}

	@Test
	void probeTicketAndWaitInsideEntityFrame() {
		SyncLoadStats s = attach();
		int w = rec.registerWorld("minecraft:overworld");
		DryRunRecorder.Frames f = rec.enter(w, E, 10, 10, DryRunPoint.ENTITY);
		clock.set(2_000);
		SyncLoadProbe.head(12, 9, SyncLoadStats.ST_FULL, true);
		SyncLoadProbe.ticket();                             // holder не было
		clock.set(2_500);
		int d = SyncLoadProbe.blockEnter(false, true);
		assertEquals(0, d);
		SyncLoadProbe.ticket();                             // прокачка очереди внутри ожидания — не считается вторично
		// вложенный вызов из задачи очереди чанков
		SyncLoadProbe.head(40, 40, SyncLoadStats.ST_OTHER, false);
		SyncLoadProbe.ret(true);
		clock.set(5_000);
		SyncLoadProbe.blockExit(d, 2_500);
		SyncLoadProbe.ret(false);
		f.exit();
		rec.serverTickEnd(1);
		SyncLoadStats.Result r = s.result();
		assertEquals(1, r.safety().max(), 1e-9);
		assertEquals(1, r.total(true, SyncLoadStats.OUT_TICKET));
		assertEquals(1, r.total(false, SyncLoadStats.OUT_NULL));
		SyncLoadStats.Row ticket = r.rows().stream().filter(x -> x.load()).findFirst().orElseThrow();
		assertEquals(E, ticket.ctx());
		assertEquals(1, ticket.blocked());
		assertEquals(0.003, ticket.meanMs(), 1e-9, "от тикета (2000) до возврата (5000)");
		SyncLoadStats.Row nested = r.rows().stream().filter(x -> !x.load()).findFirst().orElseThrow();
		assertEquals(SyncLoadStats.CTX_NESTED, nested.ctx());
		assertEquals(1, r.dist()[E][2], "расстояние 2 чанка от сущности");
		assertEquals(2, r.groupEvents()[SyncLoadStats.G_LOAD] + r.groupEvents()[SyncLoadStats.G_PROBE]);
		assertEquals(2, r.samples(), "первые события получают стек");
	}

	@Test
	void probeWaitOutsideGetChunkUsesMainPhase() {
		SyncLoadStats s = attach();
		int prev = rec.phaseEnter(DryRunRecorder.PHASE_TICK_CHUNKS);
		assertEquals(-2, SyncLoadProbe.blockEnter(false, false), "не очередь чанков (ожидание следующего тика) — мимо");
		int d = SyncLoadProbe.blockEnter(false, true);
		assertEquals(-1, d);
		SyncLoadProbe.blockExit(d, 4_000_000);
		SyncLoadProbe.head(0, 0, SyncLoadStats.ST_STRUCTURE_STARTS, false);
		SyncLoadProbe.ret(true);
		rec.phaseExit(prev);
		rec.serverTickEnd(1);
		SyncLoadStats.Result r = s.result();
		assertEquals(1, r.outsideWaits()[SyncLoadStats.CTX_TICK_CHUNKS]);
		assertEquals(4_000_000, r.outsideWaitNs()[SyncLoadStats.CTX_TICK_CHUNKS]);
		assertEquals(SyncLoadStats.CTX_TICK_CHUNKS, r.rows().get(0).ctx());
		assertEquals(1, r.byStatus()[0][SyncLoadStats.ST_STRUCTURE_STARTS][SyncLoadStats.OUT_NULL]);
	}

	@Test
	void sessionEndDetachesProbe() {
		SyncLoadStats s = new SyncLoadStats();
		DryRunSession session = new DryRunSession("t", 1, 1L << 30, Map.of(), Path.of("."), s);
		rec.start(session);
		rec.serverTickStart();
		assertNotNull(SyncLoadProbe.stats);
		rec.serverTickEnd(1);
		assertNull(SyncLoadProbe.stats, "сбор окончен — счётчик выключен");
		assertEquals(1, s.result().ticks());
	}

	@Test
	void reportRendersSection() {
		SyncLoadStats s = new SyncLoadStats();
		s.event(true, true, SyncLoadStats.ST_FULL, E, SyncLoadStats.OUT_TICKET, true, 1_000_000, true, 0, 0, 1, 1, STACK);
		s.endTick(10, 0);
		StringBuilder b = new StringBuilder();
		SyncLoadReport.markdown(b, s.result());
		assertTrue(b.toString().contains("точки безопасности"));
		assertTrue(b.toString().contains("Mob.checkSpawnObstruction"));
		assertEquals(1, SyncLoadReport.json(s.result()).getAsJsonObject("perTick").getAsJsonObject("safetyPoints")
			.get("max").getAsDouble(), 1e-9);
		assertTrue(SyncLoadReport.line(s.result()).contains("точек безопасности"));
	}
}
