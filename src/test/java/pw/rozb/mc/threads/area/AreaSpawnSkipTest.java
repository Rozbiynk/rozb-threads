package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AreaSpawnSkipTest {
	/** Ванильная проверка расстояния ({@code ChunkMap.euclideanDistanceSquared}, строго меньше). */
	private static boolean vanillaReach(int cx, int cz, double px, double pz) {
		double xd = ((cx << 4) + 8) - px, zd = ((cz << 4) + 8) - pz;
		return xd * xd + zd * zd < 16384.0;
	}

	/** VMP ({@code MixinSpawnDensityCapper}: центр чанка, не больше). */
	private static boolean vmpReach(int cx, int cz, double px, double pz) {
		double centerX = (cx << 4) + 8, centerZ = (cz << 4) + 8;
		double dx = centerX - px, dy = centerZ - pz;
		return dx * dx + dy * dy <= 16384.0;
	}

	@Test
	void reachMatchesVmpAndCoversVanilla() {
		Random r = new Random(3);
		for (int i = 0; i < 200_000; i++) {
			int cx = r.nextInt(400) - 200, cz = r.nextInt(400) - 200;
			double px = (cx << 4) + 8 + (r.nextDouble() - 0.5) * 300, pz = (cz << 4) + 8 + (r.nextDouble() - 0.5) * 300;
			assertEquals(vmpReach(cx, cz, px, pz), AreaSpawnSkip.reaches(cx, cz, px, pz));
			if (vanillaReach(cx, cz, px, pz)) assertTrue(AreaSpawnSkip.reaches(cx, cz, px, pz));
		}
		// ровно 128 блоков: VMP видит, ваниль — нет; отсечение берёт шире
		assertTrue(AreaSpawnSkip.reaches(0, 0, 8 + 128, 8));
		assertFalse(vanillaReach(0, 0, 8 + 128, 8));
		assertFalse(AreaSpawnSkip.reaches(0, 0, 8 + 128.0001, 8));
		// не число — никто не видит
		assertFalse(AreaSpawnSkip.reaches(0, 0, Double.NaN, 8));
		assertFalse(vmpReach(0, 0, Double.NaN, 8));
		assertFalse(vanillaReach(0, 0, 8, Double.NaN));
	}

	@Test
	void areaBoxIsSupersetOfEveryChunkInArea() {
		Random r = new Random(5);
		int size = 8;
		for (int i = 0; i < 20_000; i++) {
			int ax = r.nextInt(20) - 10, az = r.nextInt(20) - 10;
			long area = AreaGrid.key(ax, az);
			int cx0 = ax * size, cz0 = az * size;
			double minX = AreaSpawnSkip.center(cx0), minZ = AreaSpawnSkip.center(cz0);
			double maxX = AreaSpawnSkip.center(cx0 + size - 1), maxZ = AreaSpawnSkip.center(cz0 + size - 1);
			double px = minX + (r.nextDouble() - 0.3) * 600, pz = minZ + (r.nextDouble() - 0.3) * 600;
			boolean inBox = AreaSpawnSkip.boxDistSq(minX, minZ, maxX, maxZ, px, pz) <= AreaSpawnSkip.AREA_REACH_SQ;
			for (int cx = cx0; cx < cx0 + size; cx++) {
				for (int cz = cz0; cz < cz0 + size; cz++) {
					assertEquals(area, AreaGrid.ofChunk(cx, cz, size));
					if (AreaSpawnSkip.reaches(cx, cz, px, pz)) assertTrue(inBox, "игрок у чанка вне прямоугольника области");
				}
			}
		}
		assertTrue(Double.isNaN(AreaSpawnSkip.boxDistSq(0, 0, 10, 10, Double.NaN, 5)));
		assertEquals(0.0, AreaSpawnSkip.boxDistSq(0, 0, 10, 10, 5, 5));
		assertEquals(25.0, AreaSpawnSkip.boxDistSq(0, 0, 10, 10, 13, 14));
	}

	/**
	 * Решение по чанку против ванильной проверки лимита на игрока: категория остаётся, если хоть один достающий до чанка
	 * игрок её пропускает (строки нет — пропускает всё); убрана — значит, ванильная проверка дала бы «нет».
	 */
	@Test
	void chunkMaskEqualsPerCategoryVanillaCheck() {
		Random r = new Random(11);
		int cats = 7, full = (1 << cats) - 1;
		for (int round = 0; round < 5000; round++) {
			int n = r.nextInt(6);
			double[] x = new double[n], z = new double[n];
			int[] mask = new int[n];
			for (int j = 0; j < n; j++) {
				x[j] = (r.nextDouble() - 0.5) * 800;
				z[j] = (r.nextDouble() - 0.5) * 800;
				// без строки — всё пропускает; иначе по категориям
				mask[j] = r.nextInt(5) == 0 ? full : r.nextInt(3) == 0 ? 0 : r.nextInt(full + 1);
			}
			for (int k = 0; k < 30; k++) {
				int cx = r.nextInt(50) - 25, cz = r.nextInt(50) - 25;
				int m = AreaSpawnSkip.chunkMask(cx, cz, x, z, mask, n, full);
				for (int c = 0; c < cats; c++) {
					boolean vmp = false;
					for (int j = 0; j < n; j++) if (vmpReach(cx, cz, x[j], z[j]) && (mask[j] & 1 << c) != 0) vmp = true;
					assertEquals(vmp, (m & 1 << c) != 0, "категория " + c);
				}
			}
		}
	}

	@Test
	void noPlayersMeansNothing() {
		assertEquals(0, AreaSpawnSkip.chunkMask(0, 0, new double[0], new double[0], new int[0], 0, 127));
		// игрок далеко
		assertEquals(0, AreaSpawnSkip.chunkMask(0, 0, new double[] {1000}, new double[] {0}, new int[] {127}, 1, 127));
	}

	@Test
	void selectKeepsOrder() {
		List<String> all = List.of("monster", "creature", "ambient", "axolotls", "underground", "water", "water_ambient");
		assertEquals(List.of(), AreaSpawnSkip.select(all, 0));
		assertEquals(List.of("monster", "ambient"), AreaSpawnSkip.select(all, 0b101));
		assertEquals(all, AreaSpawnSkip.select(all, 0b1111111));
		assertEquals(List.of("water_ambient"), AreaSpawnSkip.select(all, 0b1000000));
	}

	@Test
	void centerIsMiddleBlock() {
		assertEquals(8.0, AreaSpawnSkip.center(0));
		assertEquals(-8.0, AreaSpawnSkip.center(-1));
		assertEquals(16 * 100 + 8.0, AreaSpawnSkip.center(100));
	}
}
