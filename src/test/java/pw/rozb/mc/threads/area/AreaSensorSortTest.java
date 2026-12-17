package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaSensorSortTest {
	record Pt(int id, double x, double y, double z) {
	}

	private static double distSq(Pt p, double tx, double ty, double tz) {
		double dx = p.x() - tx;
		double dy = p.y() - ty;
		double dz = p.z() - tz;
		return (dx * dx + dy * dy) + dz * dz;
	}

	private static Pt[] randomPoints(Random r, int n) {
		Pt[] out = new Pt[n];
		for (int i = 0; i < n; i++) {
			out[i] = new Pt(i, r.nextInt(201) - 100, r.nextInt(201) - 100, r.nextInt(201) - 100);
		}
		return out;
	}

	private static void assertMatchesTimSort(Pt[] items, int size, double tx, double ty, double tz) {
		Pt[] actual = Arrays.copyOf(items, items.length);
		AreaSensorSort.sortArray(actual, size, tx, ty, tz, Pt::x, Pt::y, Pt::z);
		Pt[] expected = Arrays.copyOf(items, size);
		Arrays.sort(expected, 0, size, Comparator.comparingDouble(p -> distSq(p, tx, ty, tz)));
		for (int i = 0; i < size; i++) {
			assertEquals(expected[i].id(), actual[i].id(), "mismatch at " + i + " (size=" + size + ")");
		}
		for (int i = size; i < items.length; i++) {
			assertSame(items[i], actual[i], "tail element modified at " + i);
		}
	}

	@Test
	void boundarySizesMatchTimSort() {
		Random r = new Random(7);
		int[] extraSizes = {0, 1, 2, 3, 15, 16, 17, 31, 32, 33, 64, 128, 255, 256, 257, 513, 1000, 4096, 5000};
		for (int size : extraSizes) {
			Pt[] pts = randomPoints(r, size);
			assertMatchesTimSort(pts, size, 0, 0, 0);
			assertMatchesTimSort(pts, size, -37.5, 12.25, 99.0);
		}
		for (int size = 3; size <= 260; size += 7) {
			Pt[] pts = randomPoints(r, size);
			assertMatchesTimSort(pts, size, 12.5, -4.0, 3.25);
		}
	}

	@Test
	void stabilityTieBreakingMatchesTimSort() {
		double[][] tieCoords = {
			{10, 5, 0}, {-10, 5, 0}, {0, 5, 10}, {0, 5, -10}, {10, 5, 0}, {0, 5, -10},
			{-10, 5, 0}, {0, 5, 10}, {6, 5, 8}, {6, 5, -8}, {-6, 5, 8}, {-6, 5, -8},
			{8, 5, 6}, {8, 5, -6}, {-8, 5, 6}, {-8, 5, -6},
		};
		for (int size : new int[] {3, 20, 33, 100, 257, 513, 1000}) {
			Pt[] pts = new Pt[size];
			for (int i = 0; i < size; i++) {
				double[] c = tieCoords[i % tieCoords.length];
				pts[i] = new Pt(i, c[0], c[1], c[2]);
			}
			assertMatchesTimSort(pts, size, 0, 5, 0);
		}
		Random r = new Random(11);
		for (int round = 0; round < 30; round++) {
			int size = 3 + r.nextInt(500);
			Pt[] pts = new Pt[size];
			for (int i = 0; i < size; i++) {
				double[] c = r.nextBoolean() ? tieCoords[r.nextInt(tieCoords.length)]
					: new double[] {r.nextInt(41) - 20, r.nextInt(41) - 20, r.nextInt(41) - 20};
				pts[i] = new Pt(i, c[0], c[1], c[2]);
			}
			assertMatchesTimSort(pts, size, 0, 5, 0);
		}
	}

	@Test
	void allEqualDistanceKeepsOrder() {
		double[][] sphere = {{5, 0, 0}, {-5, 0, 0}, {0, 5, 0}, {0, -5, 0}, {0, 0, 5}, {0, 0, -5}};
		for (int size : new int[] {20, 100, 500}) {
			Pt[] pts = new Pt[size];
			for (int i = 0; i < size; i++) {
				double[] c = sphere[i % sphere.length];
				pts[i] = new Pt(i, c[0], c[1], c[2]);
			}
			AreaSensorSort.sortArray(pts, size, 0, 0, 0, Pt::x, Pt::y, Pt::z);
			for (int i = 0; i < size; i++) {
				assertEquals(i, pts[i].id());
			}
		}
	}

	@Test
	void edgeDoubleValuesMatchTimSort() {
		double nan = Double.NaN;
		double inf = Double.POSITIVE_INFINITY;
		Pt[] base = {
			new Pt(0, 1e7, 0, 0),
			new Pt(1, -1e7, 0, 0),
			new Pt(2, nan, 0, 0),
			new Pt(3, 0, inf, 0),
			new Pt(4, 0, 0, 1e7),
			new Pt(5, -0.0, 0, 0),
			new Pt(6, 0, -0.0, 0),
			new Pt(7, 0, 0, -0.0),
			new Pt(8, nan, nan, nan),
			new Pt(9, inf, inf, inf),
			new Pt(10, 1e7, 1e7, 1e7),
			new Pt(11, -1e7, -1e7, -1e7),
			new Pt(12, 0, 0, 0),
			new Pt(13, -0.0, -0.0, -0.0),
			new Pt(14, Double.longBitsToDouble(0x7ff0000000001234L), 0, 0),
		};
		Random r = new Random(42);
		for (int size : new int[] {2, 15, 40, 300}) {
			Pt[] pts = new Pt[size];
			for (int i = 0; i < size; i++) {
				Pt src = base[i % base.length];
				pts[i] = new Pt(i, src.x(), src.y(), src.z());
			}
			assertMatchesTimSort(pts, size, r.nextInt(5) - 2.0, 0, 0);
		}
		Pt[] tiny = {new Pt(0, nan, 0, 0), new Pt(1, inf, 0, 0), new Pt(2, 1, 0, 0)};
		AreaSensorSort.sortArray(tiny, 3, 0, 0, 0, Pt::x, Pt::y, Pt::z);
		assertArrayEquals(new int[] {2, 1, 0}, Arrays.stream(tiny).mapToInt(Pt::id).toArray());
	}

	@Test
	void prefixSortLeavesTailUntouched() {
		Pt[] orig = randomPoints(new Random(99), 50);
		assertMatchesTimSort(orig, 30, 1, 2, 3);
	}

	@Test
	void reentrantSortDoesNotCorruptThreadLocals() {
		AtomicInteger depth = new AtomicInteger();
		Pt[] inner = randomPoints(new Random(5), 40);
		Pt[] outer = randomPoints(new Random(6), 60);
		Pt[] expectedOuter = Arrays.copyOf(outer, outer.length);
		Pt[] expectedInner = Arrays.copyOf(inner, inner.length);

		AreaSensorSort.sortArray(outer, outer.length, 3, -2, 7, p -> {
			if (depth.compareAndSet(0, 1)) {
				AreaSensorSort.sortArray(inner, inner.length, -1, 4, 2, Pt::x, Pt::y, Pt::z);
			}
			return ((Pt) p).x();
		}, p -> ((Pt) p).y(), p -> ((Pt) p).z());

		Arrays.sort(expectedInner, Comparator.comparingDouble(p -> distSq(p, -1, 4, 2)));
		Arrays.sort(expectedOuter, Comparator.comparingDouble(p -> distSq(p, 3, -2, 7)));
		for (int i = 0; i < inner.length; i++) assertEquals(expectedInner[i].id(), inner[i].id());
		for (int i = 0; i < outer.length; i++) assertEquals(expectedOuter[i].id(), outer[i].id());
	}

	@Test
	void concurrentSortsMatchTimSort() throws Exception {
		int threads = 8;
		int rounds = 500;
		ExecutorService pool = Executors.newFixedThreadPool(threads);
		CountDownLatch ready = new CountDownLatch(threads);
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(threads);
		AtomicReference<Throwable> err = new AtomicReference<>();
		int[] sizes = {15, 120, 400};
		try {
			for (int t = 0; t < threads; t++) {
				int seed = 1000 + t;
				pool.submit(() -> {
					Random r = new Random(seed);
					ready.countDown();
					try {
						start.await();
						for (int i = 0; i < rounds; i++) {
							int size = sizes[i % sizes.length];
							Pt[] pts = randomPoints(r, size);
							assertMatchesTimSort(pts, size, r.nextDouble() * 10 - 5, 0, r.nextDouble() * 10 - 5);
						}
					} catch (Throwable e) {
						err.compareAndSet(null, e);
					} finally {
						done.countDown();
					}
				});
			}
			assertTrue(ready.await(5, TimeUnit.SECONDS));
			start.countDown();
			assertTrue(done.await(20, TimeUnit.SECONDS));
		} finally {
			pool.shutdownNow();
		}
		assertNull(err.get());
	}
}
