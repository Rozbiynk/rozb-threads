package pw.rozb.mc.threads.debugreport;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Кольцевой буфер отладочной отправки: сводки тика и события за последние {@code retentionMillis} (не меньше 10 минут),
 * с пределом числа записей. Отправленное помнится курсором: обычная пачка берёт неотправленное, пачка сбоя — весь буфер
 * (видно, что предшествовало сбою). Неотправленное не копится отдельно: не ушла пачка — её записи остаются в буфере и
 * идут со следующей, пока буфер их не вытеснит. Потокобезопасен: события пишут потоки областей и пула.
 *
 * <p>Повторы события (тот же вид, сообщение, стек, тип сущности, место) не копируются, а считаются в {@code count}
 * записи — пока запись не взята в пачку; после этого повтор заводит новую запись.
 */
public final class DebugBuffer {
	public static final long RETENTION_MIN_MILLIS = 10 * 60_000L;
	public static final int MAX_EVENTS = 300;

	/** Самая тяжёлая область сводки: мир, индекс области, время её работы за один проход фазы. */
	public record HotArea(String dim, int ax, int az, double ms) {
	}

	/** Сборки мусора за промежуток сводки: число сборок и суммарное время (мс) по {@code GarbageCollectorMXBean}. */
	public record Gc(long count, long ms) {
	}

	/**
	 * Сводка тика за промежуток: {@code t} — конец промежутка (epoch ms), {@code ticks} — тиков сервера, время тика
	 * (медиана, p95, p99, максимум, мс), медианы фаз (мс на тик сервера), медианы числа областей ({@code null} — фазы
	 * областей в промежутке не было: этап выключен или режим «только статистика»), сущностей и игроков на тик,
	 * опциональная статистика сборок мусора за промежуток ({@code gc}).
	 */
	public record Summary(long t, int ticks, double med, double p95, double p99, double max, Map<String, Double> phases,
			Integer areas, int entities, int players, HotArea hotArea, Gc gc) {
		/** Без статистики GC (для тестов). */
		public Summary(long t, int ticks, double med, double p95, double p99, double max, Map<String, Double> phases,
				Integer areas, int entities, int players, HotArea hotArea) {
			this(t, ticks, med, p95, p99, max, phases, areas, entities, players, hotArea, null);
		}
	}

	/** Событие; {@code entity}, {@code dim}, {@code ax}, {@code az} — {@code null}, если неизвестно. */
	public record Event(long t, String type, long count, String msg, List<String> stack, String entity, String dim,
			Integer ax, Integer az) {
	}

	/** Взятое в пачку: копии записей и номера последних, чтобы после отправки сдвинуть курсор. */
	public record Snapshot(List<Summary> summaries, List<Event> events, long lastSummary, long lastEvent) {
	}

	private static final class Ev {
		final long id;
		final String key;
		final long t;
		final String type, msg, entity, dim;
		final List<String> stack;
		final Integer ax, az;
		long count;

		Ev(long id, String key, long t, String type, long count, String msg, List<String> stack, String entity, String dim,
				Integer ax, Integer az) {
			this.id = id;
			this.key = key;
			this.t = t;
			this.type = type;
			this.count = count;
			this.msg = msg;
			this.stack = stack;
			this.entity = entity;
			this.dim = dim;
			this.ax = ax;
			this.az = az;
		}

		Event copy() {
			return new Event(t, type, count, msg, stack, entity, dim, ax, az);
		}
	}

	private record Sm(long id, Summary s) {
	}

	private final long retention;
	private final int maxSummaries;
	private final ArrayDeque<Sm> summaries = new ArrayDeque<>();
	private final ArrayDeque<Ev> events = new ArrayDeque<>();
	/** Ещё не взятые в пачку события по ключу повтора. */
	private final HashMap<String, Ev> open = new HashMap<>();
	private long nextId = 1;
	private long sentSummary, sentEvent;

	/**
	 * {@code retentionMillis} — сколько держать (берётся не меньше {@link #RETENTION_MIN_MILLIS}), {@code summaryMillis}
	 * — промежуток сводки: по ним — предел числа сводок.
	 */
	public DebugBuffer(long retentionMillis, long summaryMillis) {
		retention = Math.max(RETENTION_MIN_MILLIS, retentionMillis);
		maxSummaries = (int) Math.max(4, retention / Math.max(1000, summaryMillis) + 2);
	}

	public synchronized void addSummary(Summary s) {
		if (s == null) return;
		summaries.addLast(new Sm(nextId++, s));
		while (summaries.size() > maxSummaries) summaries.removeFirst();
		prune(s.t());
	}

	/** Событие; {@code stack} уже сжат ({@link DebugText#stack}), {@code msg} очищен. */
	public synchronized void addEvent(long t, String type, long count, String msg, List<String> stack, String entity, String dim,
			Integer ax, Integer az) {
		if (count <= 0) return;
		List<String> st = stack == null ? List.of() : List.copyOf(stack);
		String key = type + '\u0000' + msg + '\u0000' + entity + '\u0000' + dim + '\u0000' + ax + '\u0000' + az + '\u0000' + st.hashCode();
		Ev e = open.get(key);
		if (e != null && Objects.equals(e.stack, st)) {
			e.count += count;
			return;
		}
		e = new Ev(nextId++, key, t, type, count, msg, st, entity, dim, ax, az);
		events.addLast(e);
		open.put(key, e);
		while (events.size() > MAX_EVENTS) {
			Ev old = events.removeFirst();
			open.remove(old.key, old);
		}
		prune(t);
	}

	/**
	 * Взять записи в пачку: {@code full} — весь буфер, иначе только неотправленное. Повторы взятых событий дальше
	 * заводят новые записи.
	 */
	public synchronized Snapshot take(boolean full, long now) {
		prune(now);
		List<Summary> ss = new ArrayList<>();
		long lastS = sentSummary, lastE = sentEvent;
		for (Sm s : summaries) {
			if (full || s.id > sentSummary) ss.add(s.s);
			lastS = Math.max(lastS, s.id);
		}
		List<Event> es = new ArrayList<>();
		for (Ev e : events) {
			if (full || e.id > sentEvent) es.add(e.copy());
			lastE = Math.max(lastE, e.id);
		}
		open.clear();
		return new Snapshot(ss, es, lastS, lastE);
	}

	/** Пачка с этими записями дошла: дальше они не неотправленные. */
	public synchronized void commit(Snapshot s) {
		sentSummary = Math.max(sentSummary, s.lastSummary());
		sentEvent = Math.max(sentEvent, s.lastEvent());
	}

	public synchronized int summaryCount() {
		return summaries.size();
	}

	public synchronized int eventCount() {
		return events.size();
	}

	private void prune(long now) {
		long edge = now - retention;
		while (!summaries.isEmpty() && summaries.peekFirst().s.t() < edge) summaries.removeFirst();
		while (!events.isEmpty() && events.peekFirst().t < edge) {
			Ev old = events.removeFirst();
			open.remove(old.key, old);
		}
	}
}
