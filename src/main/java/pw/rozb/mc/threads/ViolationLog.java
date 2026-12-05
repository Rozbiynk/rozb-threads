package pw.rozb.mc.threads;

import pw.rozb.mc.threads.debugreport.DebugReporter;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Счётчик нарушений и несколько последних мест (без содержимого: только где и какая операция). Потокобезопасен.
 * Пишут проверка инвариантов фазы трекера (этап 1) и отказ её параллельной части; дальше — этап 2 (см. «Нарушения»
 * в ). Включён отладочный режим — нарушение уходит и туда ({@link DebugReporter#violation}), кроме
 * {@link #recordLocal}: там вызывающий шлёт своё событие (с местом или как сбой).
 */
public final class ViolationLog {
	public static final int KEEP = 10;
	private static final int MAX_PLACE = 200;

	private final AtomicLong count = new AtomicLong();
	private final ArrayDeque<String> recent = new ArrayDeque<>();

	public void record(String place) {
		record(place, 1);
	}

	/** {@code n} одинаковых нарушений одним местом (проверка инвариантов считает пачкой за тик). */
	public void record(String place, long n) {
		if (n <= 0) return;
		DebugReporter.violation(place, n, null);
		count(place, n);
	}

	/** Только счётчик и последние места, без отладочной отправки: событие шлёт вызывающий. */
	public void recordLocal(String place) {
		count(place, 1);
	}

	private void count(String place, long n) {
		count.addAndGet(n);
		String p = place == null ? "?" : place.length() > MAX_PLACE ? place.substring(0, MAX_PLACE) + "…" : place;
		synchronized (recent) {
			if (recent.size() >= KEEP) recent.removeFirst();
			recent.addLast(p);
		}
	}

	public long count() {
		return count.get();
	}

	/** Последние места, от старых к новым; копия. */
	public List<String> recent() {
		synchronized (recent) {
			return List.copyOf(recent);
		}
	}
}
