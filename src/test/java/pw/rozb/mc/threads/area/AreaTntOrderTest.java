package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class AreaTntOrderTest {
	private static final int SIZE = 8;
	private final AreaTntOrder order = new AreaTntOrder();
	private final Long2ObjectLinkedOpenHashMap<List<Body>> byArea = new Long2ObjectLinkedOpenHashMap<>();
	private final List<Body> world = new ArrayList<>(), main = new ArrayList<>();
	private final List<Integer> reasons = new ArrayList<>();
	private int checks;

	private record Body(double x, double z, double vx, double vz, double width, double extra, boolean tnt) {
		long area() {
			return AreaGrid.ofChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4, SIZE);
		}
	}

	private Body add(boolean onMain, Body e) {
		world.add(e);
		if (onMain) main.add(e);
		else byArea.computeIfAbsent(e.area(), a -> new ArrayList<>()).add(e);
		return e;
	}

	private Body tnt(boolean onMain, double x, double z) {
		return tnt(onMain, x, z, 0, 0, 4);
	}

	private Body tnt(boolean onMain, double x, double z, double vx, double vz, float power) {
		order.tnt(SIZE, onMain, x, 131.5, z, vx, 0, vz, power);
		return add(onMain, new Body(x, z, vx, vz, 0.98, 0, true));
	}

	private Body entity(boolean onMain, double x, double z) {
		return entity(onMain, x, z, 0, 0, 1, 0);
	}

	private Body entity(boolean onMain, double x, double z, double vx, double vz, double width, double extra) {
		return add(onMain, new Body(x, z, vx, vz, width, extra, false));
	}

	private int promote() {
		return order.promote(byArea, main, (e, from) -> {
			checks++;
			if (!e.tnt) order.entity(from, e.x, e.z, e.vx, e.vz, e.width, e.extra);
		});
	}

	private List<Body> merge(int moved) {
		List<Body> result = new ArrayList<>();
		order.merge(world::forEach, main, Body::area, (e, mi) -> {
			result.add(e);
			reasons.add(mi);
		});
		assertEquals(main.size() + moved, result.size());
		AreaCheck.Ticks<Body> ticks = new AreaCheck.Ticks<>();
		var tick = ticks.wrap(e -> {});
		byArea.values().forEach(b -> b.forEach(tick));
		result.forEach(tick);
		AreaCheck check = new AreaCheck("TNT");
		ticks.check(List.of(world), check, Body::toString);
		assertEquals(0, check.violations(), () -> check.examples().toString());
		return result;
	}

	private void clear() {
		order.clear();
		byArea.clear();
		world.clear();
		main.clear();
		reasons.clear();
		checks = 0;
	}

	@Test
	void noTntDoesNotScanAnyList() {
		Body item = entity(false, 40, 44);
		entity(true, 40, 44);
		assertEquals(0, promote());
		assertEquals(0, checks);
		assertSame(item, byArea.get(0L).getFirst());
		assertFalse(order.active());
	}

	@Test
	void pushedOutDefersTheUnfinishedSuffixOnlyInABucketWithTnt() {
		// Взрывы A уже прошли. B у X=112,5 после них вылетает в полосу перед взрывом C.
		assertFalse(AreaSpeed.nearBorder(112.5, 64.5, 0, 0, SIZE, 9));
		assertTrue(AreaSpeed.nearBorder(112.5, 64.5, 4.2, 0, SIZE, 9));
		List<String> bucket = List.of("A", "B", "C", "предмет");
		ArrayDeque<String> deferred = new ArrayDeque<>();
		assertEquals(4, AreaTntOrder.deferFrom(bucket, 1, true, deferred));
		assertEquals(List.of("B", "C", "предмет"), List.copyOf(deferred));
		deferred.clear();
		assertEquals(2, AreaTntOrder.deferFrom(bucket, 1, false, deferred));
		assertEquals(List.of("B"), List.copyOf(deferred));
	}

	@Test
	void loneMainTntAndItemKeepBothCreationOrders() {
		for (boolean first : new boolean[] {true, false}) {
			if (first) tnt(true, 64, 64);
			entity(false, 65, 64);
			if (!first) tnt(true, 64, 64);
			assertEquals(1, promote());
			assertTrue(byArea.isEmpty());
			assertEquals(world, merge(1));
			assertEquals(first ? List.of(0, -1) : List.of(-1, 0), reasons);
			clear();
		}
	}

	@Test
	void netherZ384Restores37Before38AndTakesWholeBuckets() {
		double x = 656.01;
		assertTrue(AreaSpeed.nearBorder(x, 372.49, 0, 0, SIZE, 9));
		assertFalse(AreaSpeed.nearBorder(x, 371.49, 0, 0, SIZE, 9));
		Body older = tnt(true, x, 372.49);   // #37, fuse 1
		Body farSameArea = entity(false, 750, 280);
		Body younger = tnt(false, x, 371.49); // #38, fuse 11
		Body cart = entity(false, x, 389);
		Body independent = entity(false, x, 900);
		List<Body> original = byArea.get(independent.area());
		assertEquals(3, promote());
		assertEquals(List.of(older, farSameArea, younger, cart), merge(3));
		assertEquals(List.of(0, -1, -1, -1), reasons);
		assertEquals(1, byArea.size());
		assertSame(original, byArea.get(independent.area()));
	}

	@Test
	void identityCursorPreservesReasonsForEqualButDistinctEntries() {
		Body a = entity(false, 40, 42);
		Body b = entity(true, 40, 42);
		Body c = tnt(true, 41, 42);
		Body d = entity(false, 40, 42);
		assertEquals(a, b);
		assertNotSame(a, b);
		assertEquals(2, promote());
		List<Body> result = merge(2);
		assertSame(a, result.get(0));
		assertSame(b, result.get(1));
		assertSame(c, result.get(2));
		assertSame(d, result.get(3));
		assertEquals(List.of(-1, 0, 1, -1), reasons);
	}

	@Test
	void aBoxCrossingIntoThePreviousAreaAlreadyTakesBothSides() {
		// 13 блоков от границы: вне полосы 12, но внутри запаса 15. Соседа надо взять и без main.
		tnt(false, 128 + 13, 64);
		tnt(false, 64, 64);
		entity(false, 220, 100);
		assertEquals(3, promote());
		assertEquals(0, checks);
		assertEquals(world, merge(3));
	}

	@Test
	void sweptTntTouchesFourAreasAtNegativeCorner() {
		tnt(false, -148, -148, 5, 5, 4); // верхний угол ровно (-128, -128)
		entity(false, -130, -120);
		entity(false, -120, -130);
		entity(false, -120, -120);
		entity(false, 12, 12);
		assertEquals(4, promote());
		assertEquals(1, byArea.size());
		assertTrue(byArea.containsKey(0L));
	}

	@Test
	void passengerTntUsesSweptMinecartAndItsOwnPower() {
		Body cart = entity(true, 103, 64, 5, 0, 0.98, 0);
		// В раскладку TNT попадает как пассажир. До следующей области достаёт только с движением корня и силой 7.
		order.tnt(SIZE, true, cart.x, 130, cart.z, cart.vx, 0, cart.vz, 7);
		add(true, new Body(103, 64, 0, 0, 0.98, 0, true));
		entity(false, 132, 64);
		assertEquals(1, promote());
		assertEquals(world, merge(1));
		assertEquals(List.of(0, 1, -1), reasons);
	}

	@Test
	void fallingBlockFromAboveAndDismountingPassengerBothCount() {
		// Высота и скорость падения цели намеренно не входят в проверку.
		tnt(false, 64, 64);
		entity(true, 64, 65); // FallingBlockEntity
		tnt(false, 600, 64);
		entity(true, 600, 65); // PASSENGER после уничтожения транспорта
		assertEquals(2, promote());
		assertEquals(world, merge(2));
	}

	@Test
	void incomingProjectileStartsInAnotherAreaAndOnlyTouchesAtEndOfTick() {
		tnt(false, 64, 64);
		entity(true, 64, 147, 0, -60, 0.25, 8);
		assertEquals(1, promote());
	}

	@Test
	void sizeAndExplosionOfMainEntityExpandItsReach() {
		assertEquals(24, AreaTntOrder.minecartExtra(4, 1));
		assertEquals(16, AreaTntOrder.minecartExtra(0, 0));
		assertEquals(56, AreaTntOrder.minecartExtra(20, 1));
		for (double extra : new double[] {8, 16, AreaTntOrder.minecartExtra(20, 1)}) {
			tnt(false, 64, 64);
			entity(true, 64 + 15 + extra, 64, 0, 0, 0.25, extra);
			assertEquals(1, promote());
			clear();
		}
		tnt(false, 64, 64);
		entity(true, 86.5, 64, 0, 0, 12, 0);
		assertEquals(1, promote());
	}

	@Test
	void sameAreaButOutsideBothSweptBoxesStaysIndependent() {
		tnt(false, 64, 64, -8, -8, 4);
		entity(true, 81.001, 64, 8, 0, 1, 0);
		entity(true, 64, 38.999, 0, -1, 1, 0); // нижняя граница TNT 41, верхняя у цели 40,999
		assertEquals(0, promote());
		assertEquals(2, checks);
	}

	@Test
	void exactContactAtEndOfTntPathCounts() {
		tnt(false, 64, 64, -8, -8, 4);
		entity(true, 64, 39, 0, -1, 1, 0);
		assertEquals(1, promote());
	}

	@Test
	void unionOfTntBoxesIsIndependentOfInsertionOrder() {
		for (int sign : new int[] {1, -1}) {
			tnt(false, 64 + sign * 38, 64 + sign * 38);
			tnt(false, 64 - sign * 38, 64 - sign * 38);
			entity(true, 64, 64); // в объединённой коробке, между двумя отдельными
			assertEquals(2, promote());
			clear();
		}
	}

	@Test
	void newlyPromotedAreaCanSendAMovingMobIntoNextOne() {
		tnt(false, 180, 64); // коробка целиком внутри (1, 0)
		entity(false, 120, 64, 44, 0, 1, 0);
		tnt(true, 40, 64);
		tnt(false, 440, 64);
		assertEquals(2, promote());
		assertEquals(world.subList(0, 3), merge(2));
		assertTrue(byArea.containsKey(AreaGrid.key(3, 0)));
	}

	@Test
	void incomingMobMustNotOvertakeTntEvenIfOnlyTheMobCrosses() {
		for (boolean onMain : new boolean[] {false, true}) {
			// Стенд: после хода коровы X=118,6, взрыв раньше хода не должен нанести урон.
			tnt(onMain, 112.5, 64.5);
			entity(false, 128.5, 64.5, -9.9, 0, 0.9, 0);
			entity(false, 166, 66);
			int moved = onMain ? 2 : 3;
			assertEquals(moved, promote());
			assertEquals(world, merge(moved));
			clear();
		}
	}

	@Test
	void oneBucketCanLinkTwoIndependentExplosionsInBothDirections() {
		tnt(false, -16, 64);
		tnt(false, 144, 64);
		entity(false, 8, 64, -9, 0, 1, 0);
		entity(false, 120, 64, 9, 0, 1, 0);
		assertEquals(4, promote());
		assertEquals(4, checks); // каждый список проверен ровно один раз
		assertEquals(world, merge(4));
	}

	@Test
	void incomingMobOutsideZAndStationaryNeighborDoNotPromote() {
		tnt(false, 112.5, 64.5);
		entity(false, 128.5, 90, -9.9, 0, 0.9, 0);
		entity(false, 133, 64.5);
		assertEquals(0, promote());
		assertEquals(2, byArea.size());
	}

	@Test
	void wideIncomingEntityCanReachSecondRing() {
		tnt(false, 112.5, 64.5);
		entity(false, 256, 64.5, -80, 0, 96, 0);
		assertEquals(2, promote());
		assertTrue(byArea.isEmpty());
	}

	@Test
	void denseStackIsCheckedAgainstMainOnce() {
		for (int i = 0; i < 2048; i++) tnt(false, 64, 64);
		entity(true, 64, 64);
		assertEquals(2048, promote());
		assertEquals(1, checks);
		assertEquals(world, merge(2048));
	}

	@Test
	void reverseChainVisitsEachBucketAtMostOnce() {
		int n = 2048;
		for (int i = n - 1; i >= 0; i--) {
			// TNT не пересекает границу. Моб у правого края достаёт до коробки следующего TNT, но не через одну.
			tnt(false, i * 128 + 16, 64);
			entity(false, i * 128 + 127.75, 64);
		}
		entity(true, 16, 64);
		assertEquals(n * 2, promote());
		assertEquals(1 + 2 * (n - 1), checks); // последнюю область уже не с чем сверять
		assertTrue(byArea.isEmpty());
		assertEquals(world, merge(n * 2));
	}

	@Test
	void twoDistantQuarriesActuallyRunTogether() {
		tnt(false, 64, 64);
		tnt(false, 72, 64);
		tnt(false, -576, 64);
		entity(true, 800, -500);
		assertEquals(0, promote());
		assertEquals(2, byArea.size());
		CyclicBarrier together = new CyclicBarrier(2);
		AreaPhase phase = new AreaPhase(2, "t-tnt-");
		try {
			AreaPhase.Result r = phase.run(byArea.keySet().toLongArray(), a -> together.await(5, TimeUnit.SECONDS),
				reqs -> fail("Не должно быть точек безопасности"), TimeUnit.SECONDS.toNanos(10));
			assertEquals(AreaPhase.Outcome.DONE, r.outcome());
			assertEquals(2, r.maxParallel());
		} finally {
			phase.close();
		}
	}

	@Test
	void unsafeTntTakesEvenRemoteBucketsWithoutTntAndClearsNextTick() {
		for (double[] p : new double[][] {
			{64, 64, 0, 0, 128}, {64, 64, 0, 0, -1}, {64, 64, 0, 0, Double.NaN},
			{Double.NaN, 64, 0, 0, 4}, {64, Double.NEGATIVE_INFINITY, 0, 0, 4},
			{64, 64, Double.NaN, 0, 4}, {64, 64, 0, Double.POSITIVE_INFINITY, 4},
			{64, 64, -80.01, 0, 4}, {64, 64, 0, 58, 32}, {Double.MAX_VALUE, 64, 0, 0, 4}
		}) {
			tnt(false, -576, 64);
			tnt(true, p[0], p[1], p[2], p[3], (float) p[4]);
			entity(false, 10000, 50);
			assertEquals(2, promote());
			assertTrue(byArea.isEmpty());
			assertEquals(world, merge(2));
			clear();
		}
		tnt(false, 24, 64, 80, 0, 4);
		entity(false, 10000, 50);
		assertEquals(0, promote());
	}

	@Test
	void onlyNonFiniteVerticalComponentsTriggerFallback() {
		for (double[] y : new double[][] {{Double.NaN, 0}, {128, Double.POSITIVE_INFINITY}, {128, -4096}}) {
			order.tnt(SIZE, true, 64, y[0], 64, 0, y[1], 0, 4);
			entity(false, 10_000, 50);
			assertEquals(Double.isFinite(y[0]) && Double.isFinite(y[1]) ? 0 : 1, promote());
			clear();
			assertFalse(order.active());
		}
	}

	@Test
	void powerAndTravelExactlyAtLimitDoNotTakeRemoteArea() {
		tnt(true, 64, 64, 57, 0, 32); // 2 × 32 + 7 + 57 = 128
		entity(false, 64, 64);
		Body far = entity(false, 10_000, 50);
		assertEquals(1, promote());
		assertSame(far, byArea.get(far.area()).getFirst());
	}

	@Test
	void unsafeTargetTakesOnlyTntAreas() {
		for (double v : new double[] {Double.NaN, Double.POSITIVE_INFINITY, -81}) {
			tnt(false, 64, 64);
			tnt(false, -576, 64);
			entity(true, 1064, 64, v, 0, 1, 0);
			Body other = entity(false, 900, 64);
			assertEquals(2, promote());
			assertTrue(byArea.containsKey(other.area()));
			clear();
		}
	}

	@Test
	void emptyMarkedAreaDoesNotTriggerMerge() {
		tnt(true, 64, 64);
		entity(false, 900, 64);
		assertEquals(0, promote());
		assertEquals(0, checks);
	}
}
