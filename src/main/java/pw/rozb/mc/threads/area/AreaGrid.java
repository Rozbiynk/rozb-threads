package pw.rozb.mc.threads.area;

/**
 * Сетка областей (этап 2): область — квадрат {@code size × size} чанков, ключ — номера области по осям в одном
 * {@code long}. Поток области владеет своей областью и соседними (замок 3×3), поэтому две области могут тикать
 * одновременно, только если их номера отличаются больше чем на 2 хотя бы по одной оси. Чистая Java.
 */
public final class AreaGrid {
	private AreaGrid() {
	}

	public static long key(int areaX, int areaZ) {
		return ((long) areaX << 32) | (areaZ & 0xFFFFFFFFL);
	}

	public static int x(long key) {
		return (int) (key >> 32);
	}

	public static int z(long key) {
		return (int) key;
	}

	/** Область чанка при размере области {@code size} чанков. */
	public static long ofChunk(int chunkX, int chunkZ, int size) {
		// Арифметический сдвиг округляет вниз и при отрицательных координатах.
		if (size > 0 && (size & (size - 1)) == 0) {
			int shift = Integer.numberOfTrailingZeros(size);
			return key(chunkX >> shift, chunkZ >> shift);
		}
		return key(Math.floorDiv(chunkX, size), Math.floorDiv(chunkZ, size));
	}

	/** Пересекаются ли замки 3×3 двух областей. */
	public static boolean conflict(long a, long b) {
		return Math.abs((long) x(a) - x(b)) <= 2 && Math.abs((long) z(a) - z(b)) <= 2;
	}

	/** Лежит ли чанк внутри замка 3×3 области {@code owner}. */
	public static boolean owns(long owner, int chunkX, int chunkZ, int size) {
		long s = size;
		long ax = x(owner), az = z(owner);
		return chunkX >= (ax - 1) * s && chunkX < (ax + 2) * s
			&& chunkZ >= (az - 1) * s && chunkZ < (az + 2) * s;
	}

	public static String text(long key) {
		return x(key) + "," + z(key);
	}
}
