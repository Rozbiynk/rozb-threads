package pw.rozb.mc.threads.area;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Итог одной проверки инвариантов фазы областей ({@link AreaInvariants}) и общий счёт всех проверок. Нарушения
 * копятся по видам с несколькими примерами (только где и что: тип и номер сущности, координаты). Сами правила, которым
 * не нужны классы Minecraft, — здесь же: проверяются юнит-тестами. Чистая Java.
 */
public final class AreaCheck {
	private static final int KEEP_EXAMPLES = 5;

	final String where;
	final Map<String, Long> kinds = new LinkedHashMap<>();
	final List<String> examples = new ArrayList<>();
	/** Сколько объектов сверено, по частям проверки (сущности, отложенные тики, POI). */
	final Map<String, Long> objects = new LinkedHashMap<>();

	public AreaCheck(String where) {
		this.where = where;
	}

	public void add(String kind, String example) {
		kinds.merge(kind, 1L, Long::sum);
		if (examples.size() < KEEP_EXAMPLES) examples.add(kind + " (" + example + ")");
	}

	public void counted(String part, long n) {
		objects.merge(part, n, Long::sum);
	}

	public long violations() {
		long n = 0;
		for (long v : kinds.values()) n += v;
		return n;
	}

	public Map<String, Long> kinds() {
		return kinds;
	}

	public List<String> examples() {
		return examples;
	}

	public long objects() {
		long n = 0;
		for (long v : objects.values()) n += v;
		return n;
	}

	/**
	 * Счёт тиков сущностей за один тик мира: обёртка обработчика пишет каждую тикнутую сущность (потоки областей и
	 * главный поток — вперемешку), главный поток после фазы сверяет с раскладкой. Только {@code strict}.
	 */
	public static final class Ticks<T> {
		private final ConcurrentLinkedQueue<T> ticked = new ConcurrentLinkedQueue<>();

		public Consumer<T> wrap(Consumer<T> tick) {
			return e -> {
				ticked.add(e);
				tick.accept(e);
			};
		}

		/**
		 * Каждая разложенная сущность тикнула ровно один раз; тикнуть то, чего не было в раскладке, нельзя. Ваниль за
		 * тик зовёт обработчик один раз на сущность списка; второй вызов — двойной тик (сущность в двух областях или и в
		 * области, и на главном), пропуск — потеря тика.
		 */
		public void check(Collection<? extends Collection<T>> laidOut, AreaCheck out, Function<T, String> name) {
			IdentityHashMap<T, int[]> seen = new IdentityHashMap<>();
			long n = 0;
			for (Collection<T> part : laidOut) {
				for (T e : part) {
					n++;
					if (seen.put(e, new int[1]) != null) out.add("сущность разложена дважды", name.apply(e));
				}
			}
			for (T e : ticked) {
				int[] c = seen.get(e);
				if (c == null) {
					out.add("тикнула сущность не из раскладки", name.apply(e));
					seen.put(e, c = new int[] {1});
					continue;
				}
				if (++c[0] == 2) out.add("сущность тикнула дважды за тик", name.apply(e));
			}
			for (var en : seen.entrySet()) {
				if (en.getValue()[0] == 0) out.add("сущность из раскладки не тикнула", name.apply(en.getKey()));
			}
			out.counted("тиков сущностей", n);
		}
	}

	/**
	 * Голова очереди — наименьший элемент по её порядку: иначе очередь испорчена (запись без защиты из двух потоков).
	 * {@code all} — все элементы очереди вместе с головой.
	 */
	public static <T> boolean headIsLeast(T head, Iterable<? extends T> all, Comparator<? super T> order) {
		for (T t : all) {
			if (order.compare(t, head) < 0) return false;
		}
		return true;
	}

	/** Свободных мест у POI: от нуля до предела его типа. Нарушение — вид, иначе {@code null}. */
	public static String tickets(int free, int max) {
		if (free < 0) return "у POI свободных мест меньше нуля";
		if (free > max) return "у POI свободных мест больше предела типа";
		return null;
	}

	// общий счёт для сводки: пишет главный поток, читает поток сводки
	private static final AtomicLong CHECKS = new AtomicLong(), OBJECTS = new AtomicLong(), VIOLATIONS = new AtomicLong();
	private static final Map<String, AtomicLong> PARTS = new java.util.concurrent.ConcurrentSkipListMap<>();
	private static volatile String lastKinds;

	/** Учесть проверку в общем счёте. */
	public static void account(AreaCheck c) {
		CHECKS.incrementAndGet();
		OBJECTS.addAndGet(c.objects());
		for (var e : c.objects.entrySet()) PARTS.computeIfAbsent(e.getKey(), k -> new AtomicLong()).addAndGet(e.getValue());
		long v = c.violations();
		if (v > 0) {
			VIOLATIONS.addAndGet(v);
			lastKinds = c.where + ": " + c.kinds;
		}
	}

	public static long checks() {
		return CHECKS.get();
	}

	public static long checkedObjects() {
		return OBJECTS.get();
	}

	public static long totalViolations() {
		return VIOLATIONS.get();
	}

	/** Строка для {@code /threads}: {@code null} — проверок ещё не было (режим {@code soft} или этап выключен). */
	public static String line() {
		long n = CHECKS.get();
		if (n == 0) return null;
		StringBuilder parts = new StringBuilder();
		for (var e : PARTS.entrySet()) parts.append(parts.length() == 0 ? " (" : ", ").append(e.getKey()).append(' ').append(e.getValue().get());
		if (parts.length() > 0) parts.append(')');
		String s = "Инварианты фазы областей (strict): проверок " + n + ", сверено объектов " + OBJECTS.get() + parts
			+ ", нарушений " + VIOLATIONS.get();
		String k = lastKinds;
		return k == null ? s : s + "; последние — " + k;
	}

	/** Сброс общего счёта — тесты. */
	static void resetTotals() {
		CHECKS.set(0);
		OBJECTS.set(0);
		VIOLATIONS.set(0);
		PARTS.clear();
		lastKinds = null;
	}
}
