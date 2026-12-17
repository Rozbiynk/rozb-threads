package pw.rozb.mc.threads;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaAsyncGuardTest {
	@Test
	void refusesOnlyWhenRequestedAndAsyncLoaded() {
		assertNotNull(AreaAsyncGuard.conflict(true, true));
		assertNull(AreaAsyncGuard.conflict(true, false));
		assertNull(AreaAsyncGuard.conflict(false, true));
		assertNull(AreaAsyncGuard.conflict(false, false));
	}

	@Test
	void otherConflictingModsRefuseToo() {
		for (String id : new String[] {"async", "fabrolia", "moonrise"}) {
			assertNotNull(AreaAsyncGuard.conflict(true, id::equals), id);
			assertNull(AreaAsyncGuard.conflict(false, id::equals), id);
		}
		assertNull(AreaAsyncGuard.conflict(true, id -> id.equals("lithium") || id.equals("c2me")
			|| id.equals("vmp") || id.equals("perplayerspawns")));
		String both = AreaAsyncGuard.conflict(true, id -> id.equals("async") || id.equals("fabrolia"));
		assertTrue(both.contains("Async") && both.contains("Fabrolia"), both);
	}

	@Test
	void reasonNamesAsync() {
		assertTrue(AreaAsyncGuard.conflict(true, true).contains("Async"));
	}
}
