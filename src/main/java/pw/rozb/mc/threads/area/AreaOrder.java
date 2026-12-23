package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;

import java.util.Arrays;
import java.util.WeakHashMap;
import java.util.function.LongToIntFunction;

/**
 * Порядок раздачи областей в фазе: тяжёлые первыми. {@link AreaPhase} берёт первую область списка, чей замок 3×3
 * свободен, поэтому порядок списка решает, что начнётся раньше. Длину фазы задаёт цепочка соседних тяжёлых областей
 * (толпа, большая база): если самая тяжёлая из них начнёт последней, её время прибавится к уже отработавшим соседям.
 * Чистая Java, без игры.
 */
public final class AreaOrder {
	private AreaOrder() {
	}

	/** Переставить области по убыванию веса (число сущностей, чанков); при равном весе — прежний порядок. */
	public static long[] heavyFirst(long[] areas, LongToIntFunction weight) {
		int n = areas.length;
		if (n < 2) return areas;
		long[] keys = new long[n];
		for (int i = 0; i < n; i++) keys[i] = key(weight.applyAsInt(areas[i]), i);
		return sorted(areas, keys);
	}

	/**
	 * Порядок по времени прошлого тика (ключ {@code areaOrderByTime}): тяжёлые первыми, но «тяжесть» — наносекунды,
	 * которые область заняла в прошлой фазе ({@code last}), а не число сущностей: база жителей и толпа предметов при
	 * равном числе сущностей отличаются по времени в десятки раз.
	 *
	 * <p>Области без записи (новая, на прошлом тике пустая) — оценка в той же шкале: {@code count} × среднее время на
	 * единицу {@code count} у областей с записью (по нынешнему {@code count}), чтобы новая толпа не встала в конец. Нет
	 * записи ни у одной области (первый тик) — вес равен {@code count}, как у {@link #heavyFirst}.
	 *
	 * <p>Цепочки соседей: области, чьи замки пересекаются, идут по одной, и длину фазы задаёт самая тяжёлая такая группа.
	 * Девять областей 3×3 с центром в области пересекаются замками попарно (смещения не больше 2) — их работа идёт только
	 * подряд. Ключ сортировки — время области дважды плюс время её восьми соседей этой фазы: группа соседних
	 * областей средней тяжести (база на стыке двух областей) начинает раньше одиночных областей того же веса, а внутри
	 * группы первой остаётся самая тяжёлая. Соседи вне фазы (без сущностей и спавна) не считаются.
	 *
	 * @param count  число сущностей и вес спавна области этой фазы; у области не из фазы — 0
	 * @param own    рабочая карта «область → время» (переиспользуется между тиками; главный поток), очищается здесь
	 * @return новый массив; при равном ключе — прежний порядок
	 */
	public static long[] byTime(long[] areas, Long2LongMap last, LongToIntFunction count, Long2LongOpenHashMap own) {
		int n = areas.length;
		if (n < 2) return areas;
		long[] keys = new long[n];
		long sumTime = 0, sumCount = 0;
		boolean missing = false;
		// первый проход: время из прошлого тика, у области без записи — минус (1 + count) до оценки
		for (int i = 0; i < n; i++) {
			long a = areas[i];
			int c = Math.max(0, count.applyAsInt(a));
			long t = last == null ? -1 : last.getOrDefault(a, -1L);
			if (t >= 0) {
				keys[i] = t;
				sumTime += t;
				sumCount += c;
			} else {
				keys[i] = -1L - c;
				missing = true;
			}
		}
		double perUnit = sumCount > 0 ? (double) sumTime / sumCount : sumTime > 0 ? 0 : 1;
		own.clear();
		own.defaultReturnValue(0);
		for (int i = 0; i < n; i++) {
			if (missing && keys[i] < 0) keys[i] = (long) ((-1L - keys[i]) * perUnit);
			own.put(areas[i], keys[i]);
		}
		for (int i = 0; i < n; i++) {
			long a = areas[i];
			int x = AreaGrid.x(a), z = AreaGrid.z(a);
			long score = 2 * keys[i];
			for (int dx = -1; dx <= 1; dx++) {
				for (int dz = -1; dz <= 1; dz++) {
					if (dx != 0 || dz != 0) score += own.get(AreaGrid.key(x + dx, z + dz));
				}
			}
			keys[i] = key((int) Math.min(Integer.MAX_VALUE, score), i);
		}
		return sorted(areas, keys);
	}

	/** Старшие биты — вес (обратный, чтобы сортировка по возрастанию дала убывание), младшие — прежнее место. */
	static long key(int weight, int index) {
		return ((long) (Integer.MAX_VALUE - Math.max(0, weight)) << 32) | index;
	}

	/** После сортировки вес больше не нужен. Каждый индекс читается до замены соответствующей ячейки. */
	static long[] sorted(long[] areas, long[] keys) {
		Arrays.sort(keys);
		for (int i = 0; i < keys.length; i++) keys[i] = areas[(int) keys[i]];
		return keys;
	}

	/**
	 * Времена областей прошлой фазы сущностей по мирам для {@link #byTime}: номер области не знает измерения. Ключ —
	 * мир, слабая ссылка. Только главный поток: карту следующей фазы пишут потоки областей под монитором фазы, а главный
	 * читает её после {@code recordOrder(null)} под тем же монитором.
	 */
	public static final class ByLevel {
		private final WeakHashMap<Object, Long2LongOpenHashMap> levels = new WeakHashMap<>();
		/** Рабочая карта {@link #byTime}, общая для миров (главный поток, фазы миров идут по очереди). */
		private final Long2LongOpenHashMap own = new Long2LongOpenHashMap();

		/** Порядок фазы мира по его прошлой фазе. Звать до {@link #record}: та очищает карту. */
		public long[] order(Object level, long[] areas, LongToIntFunction count) {
			return byTime(areas, levels.get(level), count, own);
		}

		/** Пустая карта времён мира для следующей фазы ({@code AreaPhase.recordOrder}). */
		public Long2LongOpenHashMap record(Object level) {
			Long2LongOpenHashMap t = levels.computeIfAbsent(level, k -> new Long2LongOpenHashMap());
			t.clear();
			return t;
		}

		/** Фаза мира прошла пустой: прошлых времён у его областей нет. */
		public void idle(Object level) {
			Long2LongOpenHashMap t = levels.get(level);
			if (t != null) t.clear();
		}
	}
}
