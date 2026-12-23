package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.RandomAccess;
import java.util.function.ToLongFunction;

/**
 * Раскладка чанков тика по областям (ключ {@code fastLayouts}, {@link AreaChunks}): записанные за {@code tickChunks}
 * чанки спавна и чанки блоков, разложенные по областям в плоских массивах (CSR-формат — без сотен {@code ArrayList}
 * на каждую пересборку). Раскладка — функция только от двух записанных последовательностей (какие объекты чанков и в
 * каком порядке) и размера области: место чанка в объекте не меняется.
 *
 * <p>Порядок областей — порядок первой встречи: сначала по чанкам спавна, потом по чанкам блоков (как у прежней
 * раскладки через {@code Long2ObjectLinkedOpenHashMap}); внутри области чанки в записанном порядке. Списки и массивы
 * раскладки неизменяемые: их делят тики и потоки областей. Чистая Java: тип чанка — параметр.
 */
final class AreaLayout<T> {
	private static final Object[] EMPTY_OBJS = new Object[0];
	private static final int[] EMPTY_OFFS = {0};

	private final Object[] spawnSeq, tickSeq;
	private final int size;
	private final long[] areas, heavyFirst;
	private final Long2IntOpenHashMap index;
	private final Object[] spawnFlat, tickFlat;
	private final int[] spawnOff, tickOff;

	private AreaLayout(Object[] spawnSeq, Object[] tickSeq, int size, long[] areas, Long2IntOpenHashMap index,
			Object[] spawnFlat, int[] spawnOff, Object[] tickFlat, int[] tickOff) {
		this.spawnSeq = spawnSeq;
		this.tickSeq = tickSeq;
		this.size = size;
		this.areas = areas;
		this.index = index;
		this.spawnFlat = spawnFlat;
		this.spawnOff = spawnOff;
		this.tickFlat = tickFlat;
		this.tickOff = tickOff;
		// Вес полностью задан раскладкой. Сортируем один раз и заменяем ключи самими областями.
		heavyFirst = new long[areas.length];
		for (int k = 0; k < areas.length; k++)
			heavyFirst[k] = AreaOrder.key(spawnCount(k) * 2 + tickCount(k), k);
		AreaOrder.sorted(areas, heavyFirst);
	}

	/** Только для чтения. Фаза копирует порядок в свой массив перед выдачей работникам. */
	long[] heavyFirst() {
		return heavyFirst;
	}

	/** Полная раскладка записанного. {@code area} — область чанка при размере {@code size}. */
	static <T> AreaLayout<T> build(List<T> spawnChunks, List<T> tickChunks, int size, ToLongFunction<T> area) {
		int sn = spawnChunks.size(), tn = tickChunks.size();
		Object[] spawnSeq = sn == 0 ? EMPTY_OBJS : spawnChunks.toArray();
		Object[] tickSeq = tn == 0 ? EMPTY_OBJS : tickChunks.toArray();
		if (sn == 0 && tn == 0) {
			Long2IntOpenHashMap idx = new Long2IntOpenHashMap(0);
			idx.defaultReturnValue(-1);
			return new AreaLayout<>(EMPTY_OBJS, EMPTY_OBJS, size, new long[0], idx, EMPTY_OBJS, EMPTY_OFFS, EMPTY_OBJS, EMPTY_OFFS);
		}
		int estAreas = Math.max(16, (sn + tn) / 24);
		Long2IntOpenHashMap index = new Long2IntOpenHashMap(estAreas);
		index.defaultReturnValue(-1);
		LongArrayList order = new LongArrayList(estAreas);
		int[] sArea = sn == 0 ? null : new int[sn];
		int[] tArea = tn == 0 ? null : new int[tn];
		int[] sCnt = new int[estAreas], tCnt = new int[estAreas];
		for (int i = 0; i < sn; i++) {
			@SuppressWarnings("unchecked")
			long a = area.applyAsLong((T) spawnSeq[i]);
			int k = index.get(a);
			if (k < 0) {
				k = order.size();
				index.put(a, k);
				order.add(a);
				if (k == sCnt.length) {
					int nc = k * 2;
					sCnt = Arrays.copyOf(sCnt, nc);
					tCnt = Arrays.copyOf(tCnt, nc);
				}
			}
			sArea[i] = k;
			sCnt[k]++;
		}
		for (int i = 0; i < tn; i++) {
			@SuppressWarnings("unchecked")
			long a = area.applyAsLong((T) tickSeq[i]);
			int k = index.get(a);
			if (k < 0) {
				k = order.size();
				index.put(a, k);
				order.add(a);
				if (k == sCnt.length) {
					int nc = k * 2;
					sCnt = Arrays.copyOf(sCnt, nc);
					tCnt = Arrays.copyOf(tCnt, nc);
				}
			}
			tArea[i] = k;
			tCnt[k]++;
		}
		int n = order.size();
		int[] sOff = new int[n + 1], tOff = new int[n + 1];
		// После расчёта смещений счётчики больше не нужны. В тех же массивах ведём позиции записи.
		int[] sPos = sCnt, tPos = tCnt;
		for (int k = 0; k < n; k++) {
			sOff[k + 1] = sOff[k] + sCnt[k];
			tOff[k + 1] = tOff[k] + tCnt[k];
			sPos[k] = sOff[k];
			tPos[k] = tOff[k];
		}
		Object[] sFlat = sn == 0 ? EMPTY_OBJS : new Object[sn];
		for (int i = 0; i < sn; i++) sFlat[sPos[sArea[i]]++] = spawnSeq[i];
		Object[] tFlat = tn == 0 ? EMPTY_OBJS : new Object[tn];
		for (int i = 0; i < tn; i++) tFlat[tPos[tArea[i]]++] = tickSeq[i];
		return new AreaLayout<>(spawnSeq, tickSeq, size, order.toLongArray(), index, sFlat, sOff, tFlat, tOff);
	}

	/** Записано ровно то же, что в эту раскладку: те же объекты в том же порядке, тот же размер области. */
	boolean sameInput(List<T> spawnChunks, List<T> tickChunks, int size) {
		return this.size == size && same(spawnSeq, spawnChunks) && same(tickSeq, tickChunks);
	}

	private static boolean same(Object[] seq, List<?> in) {
		int n = seq.length;
		if (in.size() != n) return false;
		for (int i = 0; i < n; i++) if (seq[i] != in.get(i)) return false;
		return true;
	}

	/** Области в порядке первой встречи (копия). */
	long[] areas() {
		return areas.clone();
	}

	int areaCount() {
		return areas.length;
	}

	long area(int k) {
		return areas[k];
	}

	/** Номер области {@code area} в плоских массивах, или {@code -1}, если такой области нет. */
	int indexOf(long area) {
		return index.get(area);
	}

	int spawnStart(int k) {
		return spawnOff[k];
	}

	int spawnEnd(int k) {
		return spawnOff[k + 1];
	}

	int spawnCount(int k) {
		return spawnOff[k + 1] - spawnOff[k];
	}

	@SuppressWarnings("unchecked")
	T spawnAt(int flatIndex) {
		return (T) spawnFlat[flatIndex];
	}

	int tickStart(int k) {
		return tickOff[k];
	}

	int tickEnd(int k) {
		return tickOff[k + 1];
	}

	int tickCount(int k) {
		return tickOff[k + 1] - tickOff[k];
	}

	@SuppressWarnings("unchecked")
	T tickAt(int flatIndex) {
		return (T) tickFlat[flatIndex];
	}

	/** Чанки спавна области по её номеру в {@link #area}. */
	List<T> spawn(int k) {
		int from = spawnOff[k], to = spawnOff[k + 1];
		return from == to ? List.of() : new Slice<>(spawnFlat, from, to);
	}

	List<T> tick(int k) {
		int from = tickOff[k], to = tickOff[k + 1];
		return from == to ? List.of() : new Slice<>(tickFlat, from, to);
	}

	/** Чанки спавна области по ключу; пусто — нет такой области. */
	List<T> spawnOf(long area) {
		int k = index.get(area);
		return k < 0 ? List.of() : spawn(k);
	}

	List<T> tickOf(long area) {
		int k = index.get(area);
		return k < 0 ? List.of() : tick(k);
	}

	/** Совпадает ли с другой раскладкой: те же области в том же порядке и те же объекты чанков в каждой (самопроверка). */
	String diff(AreaLayout<T> o) {
		if (!Arrays.equals(areas, o.areas)) return "области: " + areas.length + " против " + o.areas.length;
		for (int k = 0; k < areas.length; k++) {
			if (!sameSlice(spawnFlat, spawnOff[k], spawnOff[k + 1], o.spawnFlat, o.spawnOff[k], o.spawnOff[k + 1])) {
				return "чанки спавна области " + AreaGrid.text(areas[k]);
			}
			if (!sameSlice(tickFlat, tickOff[k], tickOff[k + 1], o.tickFlat, o.tickOff[k], o.tickOff[k + 1])) {
				return "чанки блоков области " + AreaGrid.text(areas[k]);
			}
		}
		return null;
	}

	private static boolean sameSlice(Object[] a, int af, int at, Object[] b, int bf, int bt) {
		int n = at - af;
		if (n != bt - bf) return false;
		for (int i = 0; i < n; i++) if (a[af + i] != b[bf + i]) return false;
		return true;
	}

	/** Неизменяемое окно в плоский массив (для тестов и внешнего API). */
	private static final class Slice<T> extends AbstractList<T> implements RandomAccess {
		private final Object[] data;
		private final int from, len;

		Slice(Object[] data, int from, int to) {
			this.data = data;
			this.from = from;
			this.len = to - from;
		}

		@Override
		@SuppressWarnings("unchecked")
		public T get(int index) {
			if (index < 0 || index >= len) throw new IndexOutOfBoundsException(index);
			return (T) data[from + index];
		}

		@Override
		public int size() {
			return len;
		}
	}
}
