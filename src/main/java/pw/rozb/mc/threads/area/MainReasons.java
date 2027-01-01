package pw.rozb.mc.threads.area;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/**
 * Разбивка сущностей главного потока по причинам (шаг 0): сколько сущностей на тик главный поток
 * тикает сам и сколько на это уходит времени — отдельно по каждой причине, по которой сущность не ушла в область.
 * Причина — вид ({@link Kind}) и до трёх слов-уточнений (класс сущности, класс транспорта или пассажира, id типа).
 *
 * <p>Ячейку причины ({@link Slot}) главный поток берёт при раскладке и пишет в неё время тика сущности; поиск ячейки
 * памяти не выделяет. Ячейки живут до конца работы сервера: {@link #reset} обнуляет счётчики, пустые в строку не
 * попадают. Пишет и читает один поток (главный). Чистая Java — проверяется юнит-тестами.
 */
public final class MainReasons {
	/** Вид причины. {@code title} — имя вида в итогах, остальное — как из уточнений собирается подпись ячейки. */
	public enum Kind {
		/** Правило по классу: игрок, снаряд, транспорт, предмет и прочее; третье слово — класс пассажира, если он есть. */
		CLASS("по классу"),
		/** Пассажир: тикает его транспорт, на самого пассажира приходится только проверка исчезновения. */
		PASSENGER("пассажир"),
		PORTAL("портал"),
		FOREIGN("не-ванильный тип"),
		CONFIG("из конфига"),
		PLAYER_VEHICLE("транспорт игрока"),
		FAST("быстрая"),
		/** Предмет в полосе у границы области ({@link AreaSpeed#nearBorder}): порядок пары через границу остаётся прежним. */
		BORDER("у границы области"),
		/** Вся область переходит на главный поток ради общего порядка тиков с динамитом. */
		TNT_ORDER("порядок TNT"),
		DEFERRED("отложенные из области"),
		/**
		 * Перенесённая далеко между своими тиками ({@link AreaMoved}) и ещё несущая старое место; второе слово — класс
		 * такого пассажира, если перенесён пассажир (его тик — в тике транспорта).
		 */
		MOVED("перенесённые");

		final String title;

		Kind(String title) {
			this.title = title;
		}

		String label(String a, String b, String c) {
			return switch (this) {
				case CLASS -> a + " " + b + (c == null ? "" : " с пассажиром " + c);
				case PASSENGER -> "пассажир " + a + (b == null ? "" : " в " + b);
				case PORTAL -> "портал " + a;
				case FOREIGN -> "не-ванильный " + a;
				case CONFIG -> "из конфига " + a;
				case PLAYER_VEHICLE -> "транспорт игрока " + a;
				case FAST -> "быстрая " + a;
				case BORDER -> "у границы области " + a;
				case TNT_ORDER -> "порядок TNT " + a;
				case DEFERRED -> "отложена из области " + a;
				case MOVED -> b == null ? "перенесена " + a : "транспорт " + a + " с перенесённым пассажиром " + b;
			};
		}
	}

	/** Счётчики одной причины. */
	public static final class Slot {
		final Kind kind;
		final String label;
		long count, nanos;

		Slot(Kind kind, String label) {
			this.kind = kind;
			this.label = label;
		}

		/** Ещё одна сущность этой причины: её тик занял {@code tookNanos}. */
		public void add(long tookNanos) {
			count++;
			nanos += tookNanos;
		}

		public String label() {
			return label;
		}

		public long count() {
			return count;
		}

		public long nanos() {
			return nanos;
		}
	}

	private static final class Key {
		Kind kind;
		String a, b, c;

		@Override
		public boolean equals(Object o) {
			return o instanceof Key k && kind == k.kind && Objects.equals(a, k.a) && Objects.equals(b, k.b) && Objects.equals(c, k.c);
		}

		@Override
		public int hashCode() {
			// хеш строки посчитан один раз и лежит в ней самой
			int h = kind.ordinal();
			h = 31 * h + (a == null ? 0 : a.hashCode());
			h = 31 * h + (b == null ? 0 : b.hashCode());
			return 31 * h + (c == null ? 0 : c.hashCode());
		}
	}

	private final HashMap<Key, Slot> slots = new HashMap<>();
	/** Ключ для поиска: один на всё время, чтобы поиск ячейки не выделял память. */
	private final Key probe = new Key();

	/** Ячейка причины; заводится при первом обращении. Лишние уточнения — {@code null}. */
	public Slot slot(Kind kind, String a, String b, String c) {
		probe.kind = kind;
		probe.a = a;
		probe.b = b;
		probe.c = c;
		Slot s = slots.get(probe);
		if (s != null) return s;
		Key k = new Key();
		k.kind = kind;
		k.a = a;
		k.b = b;
		k.c = c;
		s = new Slot(kind, kind.label(a, b, c));
		slots.put(k, s);
		return s;
	}

	public Slot slot(Kind kind, String a) {
		return slot(kind, a, null, null);
	}

	/** Сколько сущностей записано с прошлого {@link #reset}. */
	public long count() {
		long n = 0;
		for (Slot s : slots.values()) n += s.count;
		return n;
	}

	/** Обнулить счётчики; сами ячейки остаются (их держит вызывающий). */
	public void reset() {
		for (Slot s : slots.values()) s.count = s.nanos = 0;
	}

	/** Прибавить счётчики другого экземпляра (не разделяя объекты {@link Slot} и {@link Key}). */
	public void mergeFrom(MainReasons other) {
		for (var e : other.slots.entrySet()) {
			Slot s = e.getValue();
			if (s.count == 0) continue;
			Key k = e.getKey();
			Slot dst = slot(k.kind, k.a, k.b, k.c);
			dst.count += s.count;
			dst.nanos += s.nanos;
		}
	}

	/** Непустые ячейки: сначала самые дорогие по времени, при равном времени — где сущностей больше, затем по подписи. */
	public List<Slot> sorted() {
		List<Slot> out = new ArrayList<>();
		for (Slot s : slots.values()) if (s.count > 0) out.add(s);
		out.sort(Comparator.comparingLong((Slot s) -> -s.nanos).thenComparingLong(s -> -s.count).thenComparing(s -> s.label));
		return out;
	}

	/**
	 * Итоговая строка за {@code ticks} тиков: по каждой причине — сущностей на тик и миллисекунд на тик. В строку идут
	 * {@code top} самых дорогих причин, остальные — одной записью «прочее»; в конце — сумма и итоги по видам причин.
	 * Ничего не записано — {@code null}.
	 */
	public String line(long ticks, int top) {
		List<Slot> all = sorted();
		if (all.isEmpty()) return null;
		long t = Math.max(1, ticks);
		StringBuilder sb = new StringBuilder("Сущности главного потока по причинам за ").append(ticks)
			.append(" тиков миров (на тик: штук / мс): ");
		long restCount = 0, restNanos = 0, sumCount = 0, sumNanos = 0;
		int rest = 0;
		long[] kindCount = new long[Kind.values().length], kindNanos = new long[Kind.values().length];
		for (int i = 0; i < all.size(); i++) {
			Slot s = all.get(i);
			sumCount += s.count;
			sumNanos += s.nanos;
			kindCount[s.kind.ordinal()] += s.count;
			kindNanos[s.kind.ordinal()] += s.nanos;
			if (i < top) {
				sb.append(s.label).append(' ').append(pair(s.count, s.nanos, t)).append("; ");
			} else {
				rest++;
				restCount += s.count;
				restNanos += s.nanos;
			}
		}
		if (rest > 0) sb.append("прочее (причин: ").append(rest).append(") ").append(pair(restCount, restNanos, t)).append("; ");
		sb.append("всего ").append(pair(sumCount, sumNanos, t)).append("; по видам:");
		boolean first = true;
		for (Kind k : Kind.values()) {
			if (kindCount[k.ordinal()] == 0) continue;
			sb.append(first ? " " : ", ").append(k.title).append(' ').append(pair(kindCount[k.ordinal()], kindNanos[k.ordinal()], t));
			first = false;
		}
		return sb.toString();
	}

	private static String pair(long count, long nanos, long ticks) {
		return String.format("%.1f / %.3f", (double) count / ticks, nanos / 1e6 / ticks);
	}
}
