package pw.rozb.mc.threads.dryrun;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkCostCodecTest {
	@Test
	void roundTripKeepsEverything() {
		Random rnd = new Random(7);
		ChunkCostCodec.Builder b = new ChunkCostCodec.Builder();
		long[][] expect = new long[2000][DryRunCategory.COUNT];
		int[] xs = new int[2000], zs = new int[2000];
		for (int i = 0; i < 2000; i++) {
			// разные масштабы координат: рядом с нулём, далеко и у края мира
			xs[i] = i % 3 == 0 ? rnd.nextInt(40) - 20 : i % 3 == 1 ? rnd.nextInt(200_000) - 100_000 : 1_874_999 - i;
			zs[i] = i * 7 - 7000;
			for (int c = 0; c < DryRunCategory.COUNT; c++) {
				long v = rnd.nextInt(4) == 0 ? 0 : (long) rnd.nextInt(1 << 20) * (c + 1) + (c == 7 ? 5_000_000_000L : 0);
				expect[i][c] = v;
				if (v != 0) b.add(xs[i], zs[i], c, v);
			}
		}
		ChunkCostCodec.Chunks c = b.build();
		ChunkCostCodec.Chunks d = ChunkCostCodec.decode(ChunkCostCodec.encode(c));
		assertEquals(c.n(), d.n());
		assertArrayEquals(c.x(), d.x());
		assertArrayEquals(c.z(), d.z());
		assertArrayEquals(c.nanos(), d.nanos());
		// отсортировано по (x, z), значения — те же, что клали
		for (int i = 1; i < d.n(); i++) {
			assertTrue(d.x()[i - 1] < d.x()[i] || (d.x()[i - 1] == d.x()[i] && d.z()[i - 1] < d.z()[i]));
		}
		for (int i = 0; i < 2000; i++) {
			int j = find(d, xs[i], zs[i]);
			for (int k = 0; k < DryRunCategory.COUNT; k++) assertEquals(expect[i][k], j < 0 ? 0 : d.nanos(j, k));
		}
	}

	@Test
	void builderSumsRepeats() {
		ChunkCostCodec.Builder b = new ChunkCostCodec.Builder();
		b.add(3, -4, DryRunCategory.ENTITY.ordinal(), 10);
		b.add(3, -4, DryRunCategory.ENTITY.ordinal(), 5);
		b.add(3, -4, DryRunCategory.CHUNK.ordinal(), 7);
		b.add(-1, 0, DryRunCategory.SPAWN.ordinal(), 1);
		ChunkCostCodec.Chunks c = b.build();
		assertEquals(2, c.n());
		assertEquals(-1, c.x()[0]);
		assertEquals(15, c.nanos(1, DryRunCategory.ENTITY.ordinal()));
		assertEquals(7, c.nanos(1, DryRunCategory.CHUNK.ordinal()));
		assertEquals(22, c.sum(1, -1));
		assertEquals(15, c.sum(1, 1 << DryRunCategory.ENTITY.ordinal()));
	}

	@Test
	void emptyAndCompact() {
		ChunkCostCodec.Chunks e = new ChunkCostCodec.Builder().build();
		assertEquals(0, ChunkCostCodec.decode(ChunkCostCodec.encode(e)).n());
		// типичный чанк: две категории по нескольку микросекунд — меньше 10 байт
		ChunkCostCodec.Builder b = new ChunkCostCodec.Builder();
		for (int i = 0; i < 100; i++) {
			b.add(i, 5, DryRunCategory.CHUNK.ordinal(), 3_000);
			b.add(i, 5, DryRunCategory.SPAWN.ordinal(), 12_000);
		}
		assertTrue(ChunkCostCodec.encode(b.build()).length < 100 * 10);
	}

	@Test
	void longMapAddsAndGrows() {
		LongLongMap m = new LongLongMap(4);
		for (long k = -500; k < 500; k++) m.add(k * 1_000_003L, k);
		for (long k = -500; k < 500; k++) m.add(k * 1_000_003L, 1);
		assertEquals(1000, m.size());
		assertEquals(-499, m.get(-500 * 1_000_003L));
		assertEquals(0, m.get(17));
		assertFalse(m.contains(17));
		long[] sum = {0};
		m.forEach((k, v) -> sum[0] += v);
		assertEquals(-500 + 1000, sum[0]);
	}

	private static int find(ChunkCostCodec.Chunks c, int x, int z) {
		for (int i = 0; i < c.n(); i++) if (c.x()[i] == x && c.z()[i] == z) return i;
		return -1;
	}
}
