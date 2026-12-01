package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.ToLongFunction;

/**
 * Раскладка чанков тика по областям (ключ {@code fastLayouts}, {@link AreaChunks}): записанные за {@code tickChunks}
 * чанки спавна и чанки блоков, разложенные по областям. Раскладка — функция только от двух записанных
 * последовательностей (какие объекты чанков и в каком порядке) и размера области: место чанка в объекте не меняется.
 * Значит, если записано ровно то же, что в прошлый тик, — те же объекты в том же порядке, — прошлая раскладка и есть
 * ответ. Так бывает почти всегда: ServerCore держит списки чанков спавна и чанков блоков по 20 тиков, без перемешивания
 * ({@code optimizations.ticking.chunk.cache}); ванильное перемешивание каждый тик даст пересборку на каждом тике.
 * Сверка — сравнение ссылок подряд, сами объекты чанков не читаются (не нужно тянуть их в кэш процессора).
 *
 * <p>Порядок областей — порядок первой встречи: сначала по чанкам спавна, потом по чанкам блоков (как у прежней
 * раскладки через {@code Long2ObjectLinkedOpenHashMap}); внутри области чанки в записанном порядке. Списки раскладки
 * неизменяемые: их делят тики, отложенный спавн и потоки областей. Чистая Java: тип чанка — параметр.
 */
final class AreaLayout<T> {
	private final Object[] spawnSeq, tickSeq;
	private final int size;
	private final long[] areas;
	private final Long2IntOpenHashMap index;
	private final List<T>[] spawn, tick;

	private AreaLayout(Object[] spawnSeq, Object[] tickSeq, int size, long[] areas, Long2IntOpenHashMap index, List<T>[] spawn,
			List<T>[] tick) {
		this.spawnSeq = spawnSeq;
		this.tickSeq = tickSeq;
		this.size = size;
		this.areas = areas;
		this.index = index;
		this.spawn = spawn;
		this.tick = tick;
	}

	/** Полная раскладка записанного. {@code area} — область чанка при размере {@code size}. */
	@SuppressWarnings("unchecked")
	static <T> AreaLayout<T> build(List<T> spawnChunks, List<T> tickChunks, int size, ToLongFunction<T> area) {
		Long2IntOpenHashMap index = new Long2IntOpenHashMap();
		index.defaultReturnValue(-1);
		LongArrayList order = new LongArrayList();
		ArrayList<ArrayList<T>> s = new ArrayList<>(), t = new ArrayList<>();
		for (int pass = 0; pass < 2; pass++) {
			List<T> in = pass == 0 ? spawnChunks : tickChunks;
			for (int i = 0, n = in.size(); i < n; i++) {
				T c = in.get(i);
				long a = area.applyAsLong(c);
				int k = index.get(a);
				if (k < 0) {
					k = order.size();
					index.put(a, k);
					order.add(a);
					s.add(null);
					t.add(null);
				}
				ArrayList<ArrayList<T>> into = pass == 0 ? s : t;
				ArrayList<T> l = into.get(k);
				if (l == null) into.set(k, l = new ArrayList<>());
				l.add(c);
			}
		}
		int n = order.size();
		List<T>[] sp = new List[n], tk = new List[n];
		for (int k = 0; k < n; k++) {
			sp[k] = s.get(k) == null ? List.of() : Collections.unmodifiableList(s.get(k));
			tk[k] = t.get(k) == null ? List.of() : Collections.unmodifiableList(t.get(k));
		}
		return new AreaLayout<>(spawnChunks.toArray(), tickChunks.toArray(), size, order.toLongArray(), index, sp, tk);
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

	/** Чанки спавна области по её номеру в {@link #area}. */
	List<T> spawn(int k) {
		return spawn[k];
	}

	List<T> tick(int k) {
		return tick[k];
	}

	/** Чанки спавна области по ключу; пусто — нет такой области. */
	List<T> spawnOf(long area) {
		int k = index.get(area);
		return k < 0 ? List.of() : spawn[k];
	}

	List<T> tickOf(long area) {
		int k = index.get(area);
		return k < 0 ? List.of() : tick[k];
	}

	/** Совпадает ли с другой раскладкой: те же области в том же порядке и те же объекты чанков в каждой (самопроверка). */
	String diff(AreaLayout<T> o) {
		if (!Arrays.equals(areas, o.areas)) return "области: " + areas.length + " против " + o.areas.length;
		for (int k = 0; k < areas.length; k++) {
			if (!sameRefs(spawn[k], o.spawn[k])) return "чанки спавна области " + AreaGrid.text(areas[k]);
			if (!sameRefs(tick[k], o.tick[k])) return "чанки блоков области " + AreaGrid.text(areas[k]);
		}
		return null;
	}

	private static boolean sameRefs(List<?> a, List<?> b) {
		if (a.size() != b.size()) return false;
		for (int i = 0; i < a.size(); i++) if (a.get(i) != b.get(i)) return false;
		return true;
	}
}
