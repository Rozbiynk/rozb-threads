package pw.rozb.mc.threads.area;

import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.ToDoubleFunction;

/**
 * Быстрая стабильная сортировка кандидатов по расстоянию для сенсоров ИИ ({@code NearestItemSensor},
 * {@code NearestLivingEntitySensor}) с переиспользованием буферов на потоке.
 *
 * <p>Квадрат расстояния считается строго по ванильной формуле {@code (dx * dx + dy * dy) + dz * dz} и
 * сравнивается через {@link Double#doubleToLongBits(double)}: для неотрицательных {@code double} порядок
 * знаковых {@code long} совпадает с {@link Double#compare(double, double)}, {@code -0.0} и {@code +0.0}
 * дают единый ключ, а любые {@code NaN} канонизируются в {@code 0x7ff8000000000000L} (строго больше
 * {@code +Infinity}). Все ветки сортировки стабильны и сохраняют исходный порядок при равных расстояниях,
 * как ванильный {@code TimSort}.
 */
public final class AreaSensorSort {
	/** Действие над отсортированным снимком: валидны только первые {@code size} элементов массива. */
	@FunctionalInterface
	public interface CandidateAction<R> {
		R apply(Object[] candidates, int size);
	}

	private static final int MAX_RETAINED_CANDIDATES = 256;
	private static final int MAX_RETAINED_WORKSPACE = 4096;
	private static final int INSERTION_THRESHOLD = 32;
	private static final int MERGE_THRESHOLD = 256;
	private static final int MERGE_RUN = 16;

	private static final Object[] EMPTY = new Object[0];
	/** Свободный буфер снимка; {@code null} пока заимствован (защита от реентерабельных вызовов). */
	private static final ThreadLocal<Object[]> IDLE = ThreadLocal.withInitial(() -> EMPTY);
	/** Свободный рабочий набор потока; {@code null} пока заимствован. */
	private static final ThreadLocal<Workspace> WS = ThreadLocal.withInitial(Workspace::new);

	private AreaSensorSort() {
	}

	/**
	 * Сортирует снимок {@code list} по расстоянию до {@code origin} и передаёт его в {@code action}.
	 * Для обычных {@link ArrayList} до 256 элементов буфер снимка берётся из {@link ThreadLocal} без аллокации.
	 */
	public static <E extends Entity, R> R selectNearest(List<E> list, Entity origin, CandidateAction<R> action) {
		int size = list.size();
		if (size == 0) return action.apply(EMPTY, 0);
		double tx = origin.getX(), ty = origin.getY(), tz = origin.getZ();
		if (list.getClass() == ArrayList.class && size <= MAX_RETAINED_CANDIDATES) {
			Object[] scratch = IDLE.get();
			if (scratch != null) {
				if (scratch.length < size) scratch = new Object[Math.min(MAX_RETAINED_CANDIDATES, nextPow2(size))];
				IDLE.set(null);
				try {
					Object[] snapshot = list.toArray(scratch);
					int actualSize = (snapshot == scratch) ? size : snapshot.length;
					sortEntities(snapshot, actualSize, tx, ty, tz);
					return action.apply(snapshot, actualSize);
				} finally {
					Arrays.fill(scratch, 0, Math.min(size, scratch.length), null);
					IDLE.set(scratch);
				}
			}
		}
		Object[] snapshot = list.toArray();
		sortEntities(snapshot, snapshot.length, tx, ty, tz);
		return action.apply(snapshot, snapshot.length);
	}

	/**
	 * Сортирует {@code list} на месте по расстоянию до {@code origin} без аллокации для {@code <= 256} элементов.
	 */
	public static <E extends Entity> void sortInPlace(List<E> list, Entity origin) {
		int size = list.size();
		if (size <= 1) return;
		if (size == 2) {
			double tx = origin.getX(), ty = origin.getY(), tz = origin.getZ();
			E e0 = list.get(0), e1 = list.get(1);
			long b0 = distSqBits(e0.getX(), e0.getY(), e0.getZ(), tx, ty, tz);
			long b1 = distSqBits(e1.getX(), e1.getY(), e1.getZ(), tx, ty, tz);
			if (b0 > b1) {
				list.set(0, e1);
				list.set(1, e0);
			}
			return;
		}
		selectNearest(list, origin, (candidates, n) -> {
			writeBack(list, candidates, n);
			return null;
		});
	}

	@SuppressWarnings("unchecked")
	private static <E> void writeBack(List<E> list, Object[] candidates, int n) {
		for (int i = 0; i < n; i++) list.set(i, (E) candidates[i]);
	}

	private static void sortEntities(Object[] items, int size, double tx, double ty, double tz) {
		if (size <= 1) return;
		if (size == 2) {
			Entity e0 = (Entity) items[0], e1 = (Entity) items[1];
			long b0 = distSqBits(e0.getX(), e0.getY(), e0.getZ(), tx, ty, tz);
			long b1 = distSqBits(e1.getX(), e1.getY(), e1.getZ(), tx, ty, tz);
			if (b0 > b1) {
				items[0] = e1;
				items[1] = e0;
			}
			return;
		}
		Workspace local = WS.get();
		boolean borrowed = size <= MAX_RETAINED_WORKSPACE && local != null;
		Workspace ws = borrowed ? local : new Workspace();
		if (borrowed) WS.set(null);
		try {
			long[] bits = ws.ensureBits(size);
			Entity firstE = (Entity) items[0];
			long first = distSqBits(firstE.getX(), firstE.getY(), firstE.getZ(), tx, ty, tz);
			bits[0] = first;
			long orDiff = 0L;
			for (int i = 1; i < size; i++) {
				Entity e = (Entity) items[i];
				long b = distSqBits(e.getX(), e.getY(), e.getZ(), tx, ty, tz);
				bits[i] = b;
				orDiff |= (b ^ first);
			}
			sortByBits(items, bits, size, ws, orDiff);
		} finally {
			if (borrowed) WS.set(ws);
		}
	}

	/**
	 * Чистое ядро сортировки без классов Minecraft (для юнит-тестов): стабильно сортирует первые {@code size}
	 * элементов {@code items} по квадрату расстояния до {@code (tx, ty, tz)}.
	 */
	@SuppressWarnings("unchecked")
	public static <T> void sortArray(Object[] items, int size, double tx, double ty, double tz,
			ToDoubleFunction<T> xFn, ToDoubleFunction<T> yFn, ToDoubleFunction<T> zFn) {
		if (size <= 1) return;
		if (size == 2) {
			T i0 = (T) items[0], i1 = (T) items[1];
			long b0 = distSqBits(xFn.applyAsDouble(i0), yFn.applyAsDouble(i0), zFn.applyAsDouble(i0), tx, ty, tz);
			long b1 = distSqBits(xFn.applyAsDouble(i1), yFn.applyAsDouble(i1), zFn.applyAsDouble(i1), tx, ty, tz);
			if (b0 > b1) {
				items[0] = i1;
				items[1] = i0;
			}
			return;
		}
		Workspace local = WS.get();
		boolean borrowed = size <= MAX_RETAINED_WORKSPACE && local != null;
		Workspace ws = borrowed ? local : new Workspace();
		if (borrowed) WS.set(null);
		try {
			long[] bits = ws.ensureBits(size);
			T firstItem = (T) items[0];
			long first = distSqBits(xFn.applyAsDouble(firstItem), yFn.applyAsDouble(firstItem),
				zFn.applyAsDouble(firstItem), tx, ty, tz);
			bits[0] = first;
			long orDiff = 0L;
			for (int i = 1; i < size; i++) {
				T item = (T) items[i];
				long b = distSqBits(xFn.applyAsDouble(item), yFn.applyAsDouble(item),
					zFn.applyAsDouble(item), tx, ty, tz);
				bits[i] = b;
				orDiff |= (b ^ first);
			}
			sortByBits(items, bits, size, ws, orDiff);
		} finally {
			if (borrowed) WS.set(ws);
		}
	}

	private static long distSqBits(double ex, double ey, double ez, double tx, double ty, double tz) {
		double dx = ex - tx;
		double dy = ey - ty;
		double dz = ez - tz;
		double d = (dx * dx + dy * dy) + dz * dz;
		return Double.doubleToLongBits(d);
	}

	private static void sortByBits(Object[] items, long[] bits, int size, Workspace ws, long orDiff) {
		if (orDiff == 0L) return;
		if (size <= INSERTION_THRESHOLD) {
			insertionSort(items, bits, 0, size);
			return;
		}
		if (size <= MERGE_THRESHOLD) {
			mergeSort(items, bits, size, ws);
			return;
		}
		radixSort(items, bits, size, ws, orDiff);
	}

	private static void insertionSort(Object[] items, long[] bits, int from, int to) {
		for (int i = from + 1; i < to; i++) {
			long kb = bits[i];
			Object ko = items[i];
			int j = i - 1;
			while (j >= from && bits[j] > kb) {
				bits[j + 1] = bits[j];
				items[j + 1] = items[j];
				j--;
			}
			bits[j + 1] = kb;
			items[j + 1] = ko;
		}
	}

	private static void mergeSort(Object[] items, long[] bits, int size, Workspace ws) {
		long[] bufBits = ws.ensureBufBits(size);
		Object[] objBuf = ws.ensureObjBuf(size);
		try {
			for (int start = 0; start < size; start += MERGE_RUN) {
				insertionSort(items, bits, start, Math.min(start + MERGE_RUN, size));
			}
			boolean inBuf = false;
			for (int width = MERGE_RUN; width < size; width <<= 1) {
				long[] srcB = inBuf ? bufBits : bits;
				Object[] srcO = inBuf ? objBuf : items;
				long[] dstB = inBuf ? bits : bufBits;
				Object[] dstO = inBuf ? items : objBuf;
				for (int start = 0; start < size; start += width << 1) {
					int mid = start + width;
					if (mid >= size) {
						int len = size - start;
						System.arraycopy(srcB, start, dstB, start, len);
						System.arraycopy(srcO, start, dstO, start, len);
					} else {
						int end = Math.min(start + (width << 1), size);
						merge(srcB, srcO, dstB, dstO, start, mid, end);
					}
				}
				inBuf = !inBuf;
			}
			if (inBuf) {
				System.arraycopy(bufBits, 0, bits, 0, size);
				System.arraycopy(objBuf, 0, items, 0, size);
			}
		} finally {
			Arrays.fill(objBuf, 0, size, null);
		}
	}

	private static void merge(long[] srcB, Object[] srcO, long[] dstB, Object[] dstO, int from, int mid, int to) {
		int i = from, j = mid, k = from;
		while (i < mid && j < to) {
			if (srcB[i] <= srcB[j]) {
				dstB[k] = srcB[i];
				dstO[k] = srcO[i];
				i++;
			} else {
				dstB[k] = srcB[j];
				dstO[k] = srcO[j];
				j++;
			}
			k++;
		}
		if (i < mid) {
			int rem = mid - i;
			System.arraycopy(srcB, i, dstB, k, rem);
			System.arraycopy(srcO, i, dstO, k, rem);
		} else if (j < to) {
			int rem = to - j;
			System.arraycopy(srcB, j, dstB, k, rem);
			System.arraycopy(srcO, j, dstO, k, rem);
		}
	}

	private static void radixSort(Object[] items, long[] bits, int size, Workspace ws, long orDiff) {
		int[] idx = ws.ensureIdx(size);
		int[] idxBuf = ws.ensureIdxBuf(size);
		Object[] objBuf = ws.ensureObjBuf(size);
		int[] counts = ws.counts;
		try {
			for (int i = 0; i < size; i++) idx[i] = i;
			int[] src = idx, dst = idxBuf;
			for (int shift = 0; shift < 64; shift += 8) {
				if (((orDiff >>> shift) & 0xFFL) == 0L) continue;
				Arrays.fill(counts, 0);
				if (shift == 56) {
					for (int i = 0; i < size; i++) counts[((int) (bits[src[i]] >>> 56) & 0xFF) ^ 0x80]++;
					int pos = 0;
					for (int k = 0; k < 256; k++) {
						int c = counts[k];
						counts[k] = pos;
						pos += c;
					}
					for (int i = 0; i < size; i++) {
						int id = src[i];
						dst[counts[((int) (bits[id] >>> 56) & 0xFF) ^ 0x80]++] = id;
					}
				} else {
					for (int i = 0; i < size; i++) counts[(int) (bits[src[i]] >>> shift) & 0xFF]++;
					int pos = 0;
					for (int k = 0; k < 256; k++) {
						int c = counts[k];
						counts[k] = pos;
						pos += c;
					}
					for (int i = 0; i < size; i++) {
						int id = src[i];
						dst[counts[(int) (bits[id] >>> shift) & 0xFF]++] = id;
					}
				}
				int[] t = src;
				src = dst;
				dst = t;
			}
			for (int i = 0; i < size; i++) objBuf[i] = items[src[i]];
			System.arraycopy(objBuf, 0, items, 0, size);
		} finally {
			Arrays.fill(objBuf, 0, size, null);
		}
	}

	private static int nextPow2(int n) {
		int p = Integer.highestOneBit(n - 1) << 1;
		return p <= 0 ? n : p;
	}

	private static final class Workspace {
		long[] bits;
		long[] bufBits;
		Object[] objBuf;
		int[] idx;
		int[] idxBuf;
		final int[] counts = new int[256];

		long[] ensureBits(int size) {
			if (bits == null || bits.length < size) bits = new long[nextPow2(size)];
			return bits;
		}

		long[] ensureBufBits(int size) {
			if (bufBits == null || bufBits.length < size) bufBits = new long[bits.length];
			return bufBits;
		}

		Object[] ensureObjBuf(int size) {
			if (objBuf == null || objBuf.length < size) objBuf = new Object[bits.length];
			return objBuf;
		}

		int[] ensureIdx(int size) {
			if (idx == null || idx.length < size) idx = new int[bits.length];
			return idx;
		}

		int[] ensureIdxBuf(int size) {
			if (idxBuf == null || idxBuf.length < size) idxBuf = new int[bits.length];
			return idxBuf;
		}
	}
}
