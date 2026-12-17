package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class BrainFlatSnapshotTest {
	@Test
	void emptyAndNullReturnSharedEmptyArray() {
		Object[] fromNull = BrainFlatSnapshot.flatten(null);
		Object[] fromEmpty = BrainFlatSnapshot.flatten(Map.of());
		assertEquals(0, fromNull.length);
		assertSame(fromNull, fromEmpty);

		Map<Integer, Map<String, Set<String>>> onlyEmptySets = new TreeMap<>();
		onlyEmptySets.put(0, Map.of("core", Set.of()));
		onlyEmptySets.put(1, Map.of("idle", Set.of()));
		assertSame(fromEmpty, BrainFlatSnapshot.flatten(onlyEmptySets));
	}

	@Test
	void preservesVanillaPriorityActivityAndBehaviorOrder() {
		Map<Integer, Map<String, Set<String>>> byPriority = new TreeMap<>();

		Map<String, Set<String>> p5 = new LinkedHashMap<>();
		p5.put("idle", new LinkedHashSet<>(List.of("wander", "look")));
		p5.put("empty", new LinkedHashSet<>());
		p5.put("work", new LinkedHashSet<>(List.of("farm", "craft", "sleep")));
		byPriority.put(5, p5);

		Map<String, Set<String>> p0 = new LinkedHashMap<>();
		p0.put("core", new LinkedHashSet<>(List.of("swim", "panic", "wake")));
		byPriority.put(0, p0);

		Map<String, Set<String>> p10 = new LinkedHashMap<>();
		p10.put("meet", new LinkedHashSet<>(List.of("chat")));
		byPriority.put(10, p10);

		Object[] flat = BrainFlatSnapshot.flatten(byPriority);
		assertEquals(8, flat.length);
		assertEquals("core", flat[0]);
		assertArrayEquals(new Object[] {"swim", "panic", "wake"}, (Object[]) flat[1]);
		assertEquals("idle", flat[2]);
		assertArrayEquals(new Object[] {"wander", "look"}, (Object[]) flat[3]);
		assertEquals("work", flat[4]);
		assertArrayEquals(new Object[] {"farm", "craft", "sleep"}, (Object[]) flat[5]);
		assertEquals("meet", flat[6]);
		assertArrayEquals(new Object[] {"chat"}, (Object[]) flat[7]);
	}

	@Test
	void growsCleanlyBeyondInitialBufferCapacity() {
		Map<Integer, Map<String, Set<String>>> byPriority = new TreeMap<>();
		List<String> expectedActivities = new ArrayList<>();
		for (int p = 12; p >= 0; p--) {
			Map<String, Set<String>> byAct = new LinkedHashMap<>();
			byAct.put("act_" + p, new LinkedHashSet<>(List.of("b_" + p)));
			byPriority.put(p, byAct);
		}
		for (int p = 0; p <= 12; p++) expectedActivities.add("act_" + p);

		Object[] flat = BrainFlatSnapshot.flatten(byPriority);
		assertEquals(expectedActivities.size() * 2, flat.length);
		for (int i = 0; i < expectedActivities.size(); i++) {
			assertEquals(expectedActivities.get(i), flat[i * 2]);
			assertArrayEquals(new Object[] {"b_" + i}, (Object[]) flat[i * 2 + 1]);
		}
	}
}
