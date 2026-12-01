package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.WeakHashMap;

/**
 * Горячие области фазы сущностей: область, которая на прошлом тике одна
 * работала дольше, чем вся работа фазы, делённая на число потоков, — она и задаёт длину фазы. С гистерезисом:
 * горячая остаётся горячей, пока её время выше {@link #KEEP} порога, чтобы граница не дёргалась от тика к тику.
 * Чистая Java, без игры; только главный поток.
 */
public final class AreaHot {
	/** Доля порога, ниже которой горячая область перестаёт быть горячей. */
	static final double KEEP = 0.8;

	private LongOpenHashSet hot = new LongOpenHashSet();

	/** Пересчитать по временам областей прошлой фазы (наносекунды) и числу потоков пула. */
	public void update(Long2LongMap times, int threads) {
		long total = 0;
		for (Long2LongMap.Entry e : times.long2LongEntrySet()) total += e.getLongValue();
		LongOpenHashSet next = new LongOpenHashSet();
		if (threads > 0 && total > 0) {
			double threshold = (double) total / threads;
			for (Long2LongMap.Entry e : times.long2LongEntrySet()) {
				long a = e.getLongKey(), took = e.getLongValue();
				if (took > threshold || (hot.contains(a) && took > threshold * KEEP)) next.add(a);
			}
		}
		hot = next;
	}

	public boolean contains(long area) {
		return hot.contains(area);
	}

	public int size() {
		return hot.size();
	}

	/**
	 * Горячие области по мирам: у каждого мира свой набор и своя карта времён — номер области не знает измерения, и
	 * общий набор фаза ада перезаписывала бы набором верхнего мира. Ключ — мир, слабая ссылка (выгруженный мир уходит
	 * вместе со своими областями; значение мир не держит). Только главный поток: пишет его фаза сущностей мира после
	 * барьера, читает его тик чанков; карту времён потоки областей пишут под монитором фазы, а главный читает её после
	 * {@code recordAreas(null)} под тем же монитором — отдельной синхронизации не нужно.
	 */
	public static final class ByLevel {
		private static final class Entry {
			final AreaHot hot = new AreaHot();
			final Long2LongOpenHashMap times = new Long2LongOpenHashMap();
		}

		private final WeakHashMap<Object, Entry> levels = new WeakHashMap<>();

		/** Пустая карта времён мира для следующей фазы ({@code AreaPhase.recordAreas}). */
		public Long2LongOpenHashMap times(Object level) {
			Long2LongOpenHashMap t = levels.computeIfAbsent(level, k -> new Entry()).times;
			t.clear();
			return t;
		}

		/** Пересчитать набор мира по карте, отданной {@link #times}. */
		public void update(Object level, int threads) {
			Entry l = levels.get(level);
			if (l != null) l.hot.update(l.times, threads);
		}

		/**
		 * Фаза сущностей мира прошла пустой (ни сущностей, ни отложенного спавна): набор мира пустеет. Гистерезис
		 * {@link #KEEP} держит горячую область, пока её время в фазе выше доли порога; в пустой фазе времени нет ни у
		 * одной области — держать нечем. Такая область фазу не задаёт; её спавн со следующего тика уйдёт в фазу сущностей,
		 * и станет она снова дорогой — через тик вернётся в горячие.
		 */
		public void idle(Object level) {
			Entry l = levels.get(level);
			if (l == null) return;
			l.times.clear();
			l.hot.update(l.times, 1);
		}

		public boolean contains(Object level, long area) {
			Entry l = levels.get(level);
			return l != null && l.hot.contains(area);
		}

		public int size(Object level) {
			Entry l = levels.get(level);
			return l == null ? 0 : l.hot.size();
		}
	}
}
