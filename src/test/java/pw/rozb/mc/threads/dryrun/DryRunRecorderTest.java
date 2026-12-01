package pw.rozb.mc.threads.dryrun;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DryRunRecorderTest {
	private static final int E = DryRunCategory.ENTITY.ordinal();
	private static final int BE = DryRunCategory.BLOCK_ENTITY.ordinal();
	private static final int CH = DryRunCategory.CHUNK.ordinal();

	private final AtomicLong clock = new AtomicLong(1_000);
	private final DryRunRecorder rec = new DryRunRecorder(clock::get, Runnable::run);

	private DryRunSession session(int ticks) {
		return new DryRunSession("t", ticks, 1L << 30, Map.of("k", "v"), Path.of("."));
	}

	private void at(long t) {
		clock.set(t);
	}

	@Test
	void offByDefaultAndStartsOnNextTick() {
		assertFalse(rec.on);
		assertFalse(rec.serverTickStart());
		DryRunSession s = session(3);
		assertNull(rec.start(s));
		assertNotNull(rec.start(session(3)), "второй запуск, пока ждёт первый, — отказ");
		assertFalse(rec.on, "сбор включается только в начале тика");
		assertSame(s, rec.active());
		assertTrue(rec.serverTickStart());
		assertEquals(DryRunSession.State.COLLECTING, s.state());
	}

	@Test
	void nestedFrameTimeIsNotCountedTwice() {
		DryRunSession s = session(1);
		AtomicReference<DryRunSession> done = new AtomicReference<>();
		rec.onCollected(done::set);
		rec.start(s);
		rec.serverTickStart();
		int w = rec.registerWorld("minecraft:overworld");
		rec.worldStart(w);
		at(100);
		DryRunRecorder.Frames outer = rec.enter(w, CH, 1, 2, DryRunPoint.CHUNK);
		at(110);
		DryRunRecorder.Frames inner = rec.enter(w, E, -5, 7, DryRunPoint.ENTITY);
		at(130);
		DryRunRecorder.Frames inner2 = rec.enter(w, BE, -5, 7, DryRunPoint.BLOCK_ENTITY);
		at(131);
		inner2.exit();
		at(140);
		inner.exit();
		at(145);
		outer.exit();
		rec.phase(w, DryRunPoint.WORLD_TICK, 60);
		rec.phase(w, DryRunPoint.TICK_CHUNKS, 45);
		rec.serverTickEnd(70);

		assertFalse(rec.on, "один тик — и сбор окончен");
		assertSame(s, done.get());
		assertEquals(DryRunSession.State.ANALYZING, s.state());
		assertEquals(1, s.ticks().size());
		DryRunSession.TickRecord t = s.ticks().get(0);
		assertEquals(70, t.serverNanos());
		assertEquals(3, t.records());
		assertEquals(1, t.points()[DryRunPoint.CHUNK.ordinal()]);
		assertEquals(1, t.points()[DryRunPoint.WORLD_TICK.ordinal()]);
		DryRunSession.WorldTick wt = t.worlds().get(0);
		assertEquals(60, wt.phases()[DryRunPoint.WORLD_TICK.slot()]);
		assertEquals(45, wt.phases()[DryRunPoint.TICK_CHUNKS.slot()]);
		ChunkCostCodec.Chunks c = ChunkCostCodec.decode(wt.blob());
		assertEquals(2, c.n());
		// внешняя рамка: 100..110 и 140..145 — 15; сущность: 110..130 и 131..140 — 29; блок-сущность 1
		int iChunk = c.x()[0] == 1 ? 0 : 1, iEnt = 1 - iChunk;
		assertEquals(15, c.nanos(iChunk, CH));
		assertEquals(29, c.nanos(iEnt, E));
		assertEquals(1, c.nanos(iEnt, BE));
		long total = 0;
		for (long v : c.nanos()) total += v;
		assertEquals(145 - 100, total, "сумма своих времён = время внешней рамки целиком");
	}

	@Test
	void frameExitAfterStopStillUnwinds() {
		rec.start(session(1));
		rec.serverTickStart();
		at(0);
		DryRunRecorder.Frames f = rec.enter(0, E, 0, 0, DryRunPoint.ENTITY);
		rec.serverTickEnd(1); // сбор окончен, рамка ещё открыта
		at(5);
		f.exit();
		// новый сеанс начинается с чистого стека и пустых буферов
		DryRunSession s2 = session(1);
		rec.start(s2);
		rec.serverTickStart();
		at(10);
		DryRunRecorder.Frames g = rec.enter(0, E, 3, 3, DryRunPoint.ENTITY);
		at(14);
		g.exit();
		rec.serverTickEnd(20);
		ChunkCostCodec.Chunks c = ChunkCostCodec.decode(s2.ticks().get(0).worlds().get(0).blob());
		assertEquals(1, c.n());
		assertEquals(3, c.x()[0]);
		assertEquals(4, c.nanos(0, E));
	}

	@Test
	void tooDeepFramesAreSkippedButBalanced() {
		rec.start(session(1));
		rec.serverTickStart();
		List<DryRunRecorder.Frames> open = new ArrayList<>();
		for (int i = 0; i < DryRunRecorder.MAX_DEPTH + 5; i++) open.add(rec.enter(0, E, i, 0, DryRunPoint.ENTITY));
		for (int i = open.size() - 1; i >= 0; i--) open.get(i).exit();
		DryRunSession s = rec.active();
		rec.serverTickEnd(1);
		assertEquals(DryRunRecorder.MAX_DEPTH, s.ticks().get(0).records());
	}

	@Test
	void threadsWriteTheirOwnBuffers() throws Exception {
		DryRunSession s = session(1);
		rec.start(s);
		rec.serverTickStart();
		int threads = 6, per = 5_000;
		CountDownLatch go = new CountDownLatch(1);
		List<Thread> ts = new ArrayList<>();
		for (int t = 0; t < threads; t++) {
			int id = t;
			Thread th = new Thread(() -> {
				try {
					go.await();
				} catch (InterruptedException e) {
					return;
				}
				for (int i = 0; i < per; i++) rec.enter(0, E, id * 100, i % 10, DryRunPoint.ENTITY).exit();
			});
			th.start();
			ts.add(th);
		}
		go.countDown();
		for (Thread th : ts) th.join();
		rec.serverTickEnd(1);
		DryRunSession.TickRecord tr = s.ticks().get(0);
		assertEquals((long) threads * per, tr.records());
		ChunkCostCodec.Chunks c = ChunkCostCodec.decode(tr.worlds().get(0).blob());
		assertEquals(threads * 10, c.n());
		assertEquals((long) threads * per, s.pointCalls()[DryRunPoint.ENTITY.ordinal()]);
	}

	@Test
	void phasesFromOtherThreadsAreIgnored() throws Exception {
		DryRunSession s = session(1);
		rec.start(s);
		rec.serverTickStart();
		rec.worldStart(0);
		Thread th = new Thread(() -> rec.phase(0, DryRunPoint.WORLD_TICK, 1_000));
		th.start();
		th.join();
		rec.phase(0, DryRunPoint.WORLD_TICK, 7);
		at(100);
		rec.entitiesMark(0);
		rec.entitiesEnd(0, 130);
		rec.entitiesEnd(0, 500); // без новой отметки — не считается
		rec.serverTickEnd(1);
		long[] ph = s.ticks().get(0).worlds().get(0).phases();
		assertEquals(7, ph[DryRunPoint.WORLD_TICK.slot()]);
		assertEquals(30, ph[DryRunPoint.ENTITIES.slot()]);
	}

	@Test
	void stopFinishesAtTickEndAndCancelsPending() {
		DryRunSession s = session(100);
		rec.start(s);
		assertEquals("запуск отменён", rec.stop());
		assertNull(rec.active());
		assertNull(rec.stop());
		rec.start(s);
		rec.serverTickStart();
		rec.serverTickEnd(1);
		assertNotNull(rec.stop());
		assertTrue(rec.on, "до конца тика сбор идёт");
		rec.serverTickStart();
		rec.serverTickEnd(1);
		assertFalse(rec.on);
		assertEquals(2, s.ticks().size());
		assertEquals("остановлен командой", s.stopReason());
	}

	@Test
	void keyPacksNegativeCoordinates() {
		long k = DryRunRecorder.key(5, 7, -1_875_000, 1_874_999);
		assertEquals(5, DryRunRecorder.keyWorld(k));
		assertEquals(7, DryRunRecorder.keyCat(k));
		assertEquals(-1_875_000, DryRunRecorder.keyX(k));
		assertEquals(1_874_999, DryRunRecorder.keyZ(k));
		assertEquals(0, DryRunRecorder.keyX(DryRunRecorder.key(0, 0, 0, -1)));
		assertEquals(-1, DryRunRecorder.keyZ(DryRunRecorder.key(0, 0, 0, -1)));
	}

	@Test
	void worldsGetStableNumbers() {
		assertEquals(0, rec.registerWorld("a"));
		assertEquals(1, rec.registerWorld("b"));
		assertEquals(0, rec.registerWorld("a"));
		assertEquals(List.of("a", "b"), rec.worldNames());
	}
}
