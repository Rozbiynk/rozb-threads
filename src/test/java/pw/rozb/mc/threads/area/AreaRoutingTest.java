package pw.rozb.mc.threads.area;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import pw.rozb.mc.threads.area.util.SectionColumnMask;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AreaRoutingTest {
	@Test
	void mobRowsArePrivateAndZeroedWhenAreasChange() {
		var part = new MobCountPass.Part();
		var other = new MobCountPass.Part();
		int[] first = part.row(0);
		first[0] = 42;
		assertSame(first, part.row(0));
		assertNotSame(first, part.row(7));
		assertNotSame(first, other.row(0));
		part.reset();
		assertSame(first, part.row(-1));
		assertEquals(0, first[0]);
		assertEquals(1, part.areas.size());
	}

	@Test
	void positiveAndNegativeRulesCacheByIdentityUntilReconfiguration() {
		MainReasons reasons = new MainReasons();
		AtomicInteger calls = new AtomicInteger();
		var rules = new EntityTypeRules<String>(List.of("minecraft:pig", "example:pig"), reasons, type -> {
			calls.incrementAndGet();
			return Identifier.parse(type);
		});
		var slot = rules.reason("minecraft:pig");
		assertEquals(MainReasons.Kind.CONFIG, slot.kind);
		slot.add(10);
		reasons.reset();
		assertSame(slot, rules.reason("minecraft:pig"));
		assertEquals(0, slot.count());
		assertSame(slot, rules.reason(new String("minecraft:pig")));
		assertNull(rules.reason("minecraft:cow"));
		assertNull(rules.reason("minecraft:cow"));
		assertEquals(MainReasons.Kind.FOREIGN, rules.reason("example:pig").kind);
		assertEquals(4, calls.get());
		var next = new EntityTypeRules<String>(List.of("minecraft:cow"), reasons, Identifier::parse);
		assertNull(next.reason("minecraft:pig"));
		assertEquals(MainReasons.Kind.CONFIG, next.reason("minecraft:cow").kind);
	}

	@Test
	void latePlayerDiscardsEarlierPassengersBeforeMovementChecks() {
		PassengerScan<Object> scan = new PassengerScan<>();
		AtomicInteger passes = new AtomicInteger();
		assertTrue(scan.collect(() -> {
			assertEquals(1, passes.incrementAndGet());
			return List.<Object>of(1, 2, "player").iterator();
		}, String.class));
		assertTrue(scan.isEmpty());
		assertFalse(scan.collect(List.of(3, 2, 1), String.class));
		assertEquals(List.of(3, 2, 1), scan);
		assertFalse(scan.collect(List.of(4), String.class));
		assertEquals(List.of(4), scan);
	}

	@Test
	void pooledBucketOverwritesOldFlagsAcrossWordBoundaries() {
		var bucket = new AreaEntities.Bucket();
		for (int round = 0; round < 3; round++) {
			bucket.clear();
			for (int i = 0; i < 145; i++) bucket.append(null, i % 3 == round);
			for (int i = 0; i < 145; i++) assertEquals(i % 3 == round, bucket.border(i));
		}
	}

	@Test
	void floorDivisionMatchesForEveryWidthAtSignedEdges() {
		for (int size = 1; size <= 128; size++) {
			int[] edges = {Integer.MIN_VALUE, -size - 1, -size, -1, 0, 1, size - 1, size, size + 1, Integer.MAX_VALUE};
			for (int x : edges) for (int z : edges)
				assertEquals(AreaGrid.key(Math.floorDiv(x, size), Math.floorDiv(z, size)), AreaGrid.ofChunk(x, z, size));
		}
	}

	@Test
	void directSectionRequiresOneRepresentableKey() {
		assertTrue(SectionColumnMask.single(-1, -4, 3, -1, -4, 3));
		assertTrue(SectionColumnMask.single(-2097152, 524287, 2097151, -2097152, 524287, 2097151));
		assertFalse(SectionColumnMask.single(0, 0, 0, 1, 0, 0));
		assertFalse(SectionColumnMask.single(0, 0, 0, 0, 1, 0));
		assertFalse(SectionColumnMask.single(0, 0, 0, 0, 0, 1));
		assertFalse(SectionColumnMask.single(0, 524288, 0, 0, 524288, 0));
		assertFalse(SectionColumnMask.single(2097152, 0, 0, 2097152, 0, 0));
	}

	@Test
	void stableChunkOrderMatchesLegacyWeightsIncludingEmptyAndTies() {
		Random random = new Random(41);
		for (int n : new int[]{0, 1, 49, 97, 257}) {
			List<Long> spawn = new ArrayList<>(), tick = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				long key = random.nextLong();
				for (int j = random.nextInt(4); j > 0; j--) spawn.add(key);
				for (int j = 1 + random.nextInt(3); j > 0; j--) tick.add(key);
			}
			var layout = AreaLayout.build(spawn, tick, 8, k -> k);
			long[] expected = AreaOrder.heavyFirst(layout.areas(), key -> {
				int i = layout.indexOf(key);
				return layout.spawnCount(i) * 2 + layout.tickCount(i);
			});
			assertArrayEquals(expected, layout.heavyFirst());
			assertSame(layout.heavyFirst(), layout.heavyFirst());
		}
	}

	@Test
	void workerSeesAreaSizeBeforeWorkStarts() {
		try (AreaPhase phase = new AreaPhase(2, "test-grid-")) {
			var result = phase.run(new long[]{1, 8}, area ->
				assertEquals(AreaRuntime.areaSize(), AreaPhase.currentWorker().areaSize()), req -> fail(), 2_000_000_000L);
			assertEquals(AreaPhase.Outcome.DONE, result.outcome(), () -> String.valueOf(result.error()));
		}
	}

	@Test
	void statsKeepPeakAndResetAllCounters() {
		var s = new AreaWorkStats();
		for (int nanos : new int[]{50, 30}) {
			s.record(new AreaPhase.Result(AreaPhase.Outcome.DONE, null, 2, 1, 1, 0, 0, 2, nanos, null, 60, 30, 7));
		}
		assertEquals(4, s.areas);
		assertEquals(4, s.parallel);
		assertEquals(2, s.runs);
		assertEquals(2, s.safepoints);
		assertEquals(80, s.nanos);
		assertEquals(50, s.peakNanos);
		assertEquals(120, s.workerNanos);
		assertEquals(60, s.longestNanos);
		s.reset();
		assertEquals(0, s.areas + s.parallel + s.runs + s.safepoints + s.nanos + s.peakNanos + s.workerNanos + s.longestNanos);
	}

	@Test
	void sortingUsesPrivateScratchAndKeepsSourceOrderIntact() {
		long[] input = {9, 3, 5};
		long[] keys = {AreaOrder.key(0, 0), AreaOrder.key(1, 1), AreaOrder.key(1, 2)};
		assertSame(keys, AreaOrder.sorted(input, keys));
		assertArrayEquals(new long[]{3, 5, 9}, keys);
		assertArrayEquals(new long[]{9, 3, 5}, input);
	}
}
