package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkMapTrackingGuardTest {
	@AfterEach
	void reset() {
		ChunkMapTrackingGuard.resetForTest();
	}

	@Test
	void countsAndCapsWorkerAndForeignReports() {
		assertFalse(ChunkMapTrackingGuard.shouldReport(0));
		for (int i = 1; i <= ChunkMapTrackingGuard.MAX_REPORTS; i++) {
			assertEquals(i, ChunkMapTrackingGuard.nextWorkerHit());
			assertTrue(ChunkMapTrackingGuard.shouldReport(i));
			assertEquals(i, ChunkMapTrackingGuard.nextForeignHit());
			assertTrue(ChunkMapTrackingGuard.shouldReport(i));
		}
		long nextW = ChunkMapTrackingGuard.nextWorkerHit();
		long nextF = ChunkMapTrackingGuard.nextForeignHit();
		assertFalse(ChunkMapTrackingGuard.shouldReport(nextW));
		assertFalse(ChunkMapTrackingGuard.shouldReport(nextF));

		ChunkMapTrackingGuard.resetForTest();
		assertEquals(1L, ChunkMapTrackingGuard.nextWorkerHit());
		assertEquals(1L, ChunkMapTrackingGuard.nextForeignHit());
	}

	@Test
	void routesMainWorkerForeignAndStoppedThreads() {
		assertEquals(ChunkMapTrackingGuard.Route.PROCEED, ChunkMapTrackingGuard.route(false, true, false));
		assertEquals(ChunkMapTrackingGuard.Route.PROCEED, ChunkMapTrackingGuard.route(false, true, true));
		assertEquals(ChunkMapTrackingGuard.Route.DEFER_BARRIER, ChunkMapTrackingGuard.route(true, false, false));
		assertEquals(ChunkMapTrackingGuard.Route.DEFER_BARRIER, ChunkMapTrackingGuard.route(true, true, false));
		assertEquals(ChunkMapTrackingGuard.Route.DEFER_MAIN, ChunkMapTrackingGuard.route(false, false, false));
		assertEquals(ChunkMapTrackingGuard.Route.DROP_STOPPED, ChunkMapTrackingGuard.route(false, false, true));
	}
}
