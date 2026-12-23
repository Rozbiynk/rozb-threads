package pw.rozb.mc.threads.area.util;

import java.util.Arrays;

/**
 * Потокобезопасный компактный набор координат {@code sectionY} существующих секций сущностей в одной колонке
 * чанка {@code (chunkX, chunkZ)}. Заменяет обход {@code ConcurrentSkipListSet.subSet} на горячем пути
 * {@code EntitySectionStorage.forEachAccessibleNonEmptySection}: 0 аллокаций, 0 упаковки {@code Long}, чтение
 * без блокировок.
 *
 * <p><b>Порядок обхода.</b> Строго совпадает с ванильной сортировкой {@code SectionPos.asLong(x, y, z)}, где
 * младшие 20 бит — двухдополнительный {@code y}: сначала неотрицательные {@code y >= 0} по возрастанию, затем
 * отрицательные {@code y < 0} по возрастанию ({@code -32 .. -1}). Для всех обычных высот {@code y ∈ [-32, 31]}
 * (блоки {@code Y ∈ [-512, 511]}) данные лежат в одном {@code volatile long mask}: биты {@code 0..31} хранят
 * {@code y = 0..31}, биты {@code 32..63} хранят {@code y = -32..-1} ({@code bit = 64 + y}). Редкие секции вне
 * {@code [-32, 31]} хранятся в copy-on-write отсортированных массивах {@code extraPos} ({@code y >= 32}) и
 * {@code extraNeg} ({@code y < -32}). Записи ({@link #add}, {@link #remove}) синхронизируются снаружи общим
 * замком структуры хранилища. Чистая Java.
 */
public final class SectionColumnMask {
	/** Координаты вне диапазона SectionPos при упаковке совпадут с другой секцией. */
	public static boolean single(int x0, int y0, int z0, int x1, int y1, int z1) {
		return x0 == x1 && y0 == y1 && z0 == z1
			&& (x0 << 10 >> 10) == x0 && (z0 << 10 >> 10) == z0 && (y0 << 12 >> 12) == y0;
	}

	@FunctionalInterface
	public interface IntStopConsumer {
		/** Вернуть {@code false}, чтобы остановить обход. */
		boolean accept(int sectionY);
	}

	private static final int[] EMPTY = new int[0];

	private volatile long mask;
	/** Отсортированные по возрастанию {@code sectionY >= 32}. */
	private volatile int[] extraPos = EMPTY;
	/** Отсортированные по возрастанию {@code sectionY < -32}. */
	private volatile int[] extraNeg = EMPTY;

	/** Добавить {@code sectionY} (под внешним замком записи). */
	public void add(int sectionY) {
		if (sectionY >= 0 && sectionY < 32) {
			mask |= 1L << sectionY;
		} else if (sectionY >= -32 && sectionY < 0) {
			mask |= 1L << (64 + sectionY);
		} else if (sectionY >= 32) {
			extraPos = insertSorted(extraPos, sectionY);
		} else {
			extraNeg = insertSorted(extraNeg, sectionY);
		}
	}

	/** Удалить {@code sectionY} (под внешним замком записи); возвращает {@code true}, если колонка стала пустой. */
	public boolean remove(int sectionY) {
		if (sectionY >= 0 && sectionY < 32) {
			mask &= ~(1L << sectionY);
		} else if (sectionY >= -32 && sectionY < 0) {
			mask &= ~(1L << (64 + sectionY));
		} else if (sectionY >= 32) {
			extraPos = removeSorted(extraPos, sectionY);
		} else {
			extraNeg = removeSorted(extraNeg, sectionY);
		}
		return mask == 0L && extraPos.length == 0 && extraNeg.length == 0;
	}

	public boolean isEmpty() {
		return mask == 0L && extraPos.length == 0 && extraNeg.length == 0;
	}

	/** Битовая маска секций {@code [-32..31]}: биты {@code 0..31} — {@code y = 0..31}, биты {@code 32..63} — {@code y = -32..-1}. */
	public long mask() {
		return mask;
	}

	/** Отсортированный массив редких секций {@code y >= 32} (только чтение). */
	public int[] extraPos() {
		return extraPos;
	}

	/** Отсортированный массив редких секций {@code y < -32} (только чтение). */
	public int[] extraNeg() {
		return extraNeg;
	}

	/** Битовая маска включительно для позиций {@code [lo..hi]}, где {@code 0 <= lo <= hi <= 63}. */
	public static long bitRange(int lo, int hi) {
		return (-1L >>> (63 - (hi - lo))) << lo;
	}

	/**
	 * Обойти все {@code sectionY ∈ [minY, maxY]} в ванильном порядке {@code SectionPos.asLong}
	 * ({@code 0..+∞}, затем {@code -∞..-1}). Без блокировок и аллокаций. Возвращает {@code false}, если остановлен.
	 */
	public boolean forEachInRange(int minY, int maxY, IntStopConsumer consumer) {
		if (minY > maxY) return true;
		long m = mask;
		// 1. Неотрицательные [0..31]
		if (maxY >= 0 && minY < 32) {
			int lo = Math.max(0, minY);
			int hi = Math.min(31, maxY);
			long bits = m & bitRange(lo, hi);
			while (bits != 0L) {
				int bit = Long.numberOfTrailingZeros(bits);
				bits &= bits - 1L;
				if (!consumer.accept(bit)) return false;
			}
		}
		// 2. Неотрицательные >= 32 (редко)
		int[] pos = extraPos;
		if (pos.length != 0 && maxY >= 32) {
			for (int y : pos) {
				if (y > maxY) break;
				if (y >= minY && !consumer.accept(y)) return false;
			}
		}
		// 3. Отрицательные < -32 (редко, по возрастанию -∞..-33)
		int[] neg = extraNeg;
		if (neg.length != 0 && minY < -32) {
			for (int y : neg) {
				if (y > maxY) break;
				if (y >= minY && !consumer.accept(y)) return false;
			}
		}
		// 4. Отрицательные [-32..-1] (биты 32..63, по возрастанию -32..-1)
		if (minY < 0 && maxY >= -32) {
			int lo = Math.max(-32, minY) + 64; // 32..63
			int hi = Math.min(-1, maxY) + 64;  // 32..63
			long bits = m & bitRange(lo, hi);
			while (bits != 0L) {
				int bit = Long.numberOfTrailingZeros(bits);
				bits &= bits - 1L;
				if (!consumer.accept(bit - 64)) return false;
			}
		}
		return true;
	}

	private static int[] insertSorted(int[] arr, int v) {
		int idx = Arrays.binarySearch(arr, v);
		if (idx >= 0) return arr;
		int ins = -(idx + 1);
		int[] next = new int[arr.length + 1];
		System.arraycopy(arr, 0, next, 0, ins);
		next[ins] = v;
		System.arraycopy(arr, ins, next, ins + 1, arr.length - ins);
		return next;
	}

	private static int[] removeSorted(int[] arr, int v) {
		int idx = Arrays.binarySearch(arr, v);
		if (idx < 0) return arr;
		if (arr.length == 1) return EMPTY;
		int[] next = new int[arr.length - 1];
		System.arraycopy(arr, 0, next, 0, idx);
		System.arraycopy(arr, idx + 1, next, idx, arr.length - idx - 1);
		return next;
	}
}
