package pw.rozb.mc.threads.tracker;

import pw.rozb.mc.threads.ThreadsProps;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/**
 * Отладка фазы трекера на стенде — только свойства JVM, в конфиге их нет (на живом не задаются):
 * <ul>
 *   <li>{@code -Drozb.threads.debug.trackerFail=s1@600} — один раз бросить исключение в рабочем потоке на шаге
 *       {@code s1} (по игрокам), {@code s2} (тик трекеров, режим {@code full}) или {@code s3} (пары, {@code full}),
 *       начиная с фазы номер 600; {@code m@600} — один раз бросить исключение на главном потоке посреди проигрывания
 *       ({@code compute}) или слияния ({@code full}) — «ошибка нашего кода на главном»;</li>
 *   <li>{@code -Drozb.threads.debug.trackerHang=s2@600:20000} — один раз «зависнуть» в рабочем потоке на 20 000 мс;</li>
 *   <li>{@code -Drozb.threads.debug.shake=200} — встряска: перед каждой задачей рабочий с вероятностью 1/4 стоит
 *       случайное время до 200 мкс (расписание потоков на ПК не такое, как на хостинге).</li>
 * </ul>
 * Чистая Java: разбор строк проверяется тестами.
 */
public final class TrackerDebug implements TrackerPool.Hook {
	/** Разобранная команда «на шаге step начиная с фазы phase» (и длительность для зависания). */
	public record Trigger(String step, long phase, long millis) {
	}

	private final Trigger fail;
	private final Trigger hang;
	private final int shakeMicros;
	private final AtomicBoolean failDone = new AtomicBoolean();
	private final AtomicBoolean hangDone = new AtomicBoolean();
	/** Номер текущей фазы (пишет главный поток перед раздачей шага). */
	private volatile long phase;

	public TrackerDebug(Trigger fail, Trigger hang, int shakeMicros) {
		this.fail = fail;
		this.hang = hang;
		this.shakeMicros = Math.max(0, shakeMicros);
	}

	public static TrackerDebug fromSystemProperties() {
		return new TrackerDebug(parse(System.getProperty(ThreadsProps.DEBUG_TRACKER_FAIL), false),
			parse(System.getProperty(ThreadsProps.DEBUG_TRACKER_HANG), true),
			parseInt(System.getProperty(ThreadsProps.DEBUG_SHAKE), 0));
	}

	/** {@code s1@600} или {@code s2@600:20000}; кривое — null. */
	public static Trigger parse(String s, boolean withMillis) {
		if (s == null || s.isBlank()) return null;
		try {
			String[] a = s.strip().split("@", 2);
			if (a.length != 2 || !a[0].matches("s[123]|m")) return null;
			if (withMillis && a[0].equals("m")) return null;
			String[] b = a[1].split(":", 2);
			long phase = Long.parseLong(b[0]);
			long ms = 0;
			if (withMillis) {
				if (b.length != 2) return null;
				ms = Long.parseLong(b[1]);
				if (ms <= 0) return null;
			} else if (b.length != 1) {
				return null;
			}
			return phase < 0 ? null : new Trigger(a[0], phase, ms);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	static int parseInt(String s, int def) {
		if (s == null || s.isBlank()) return def;
		try {
			return Integer.parseInt(s.strip());
		} catch (NumberFormatException e) {
			return def;
		}
	}

	public boolean any() {
		return fail != null || hang != null || shakeMicros > 0;
	}

	public String describe() {
		StringBuilder b = new StringBuilder();
		if (fail != null) b.append("ошибка на ").append(fail.step.equals("m") ? "главном (проигрывание/слияние)" : fail.step).append(" с фазы ").append(fail.phase).append("; ");
		if (hang != null) b.append("зависание на ").append(hang.step).append(" с фазы ").append(hang.phase).append(" на ")
			.append(hang.millis).append(" мс; ");
		if (shakeMicros > 0) b.append("встряска до ").append(shakeMicros).append(" мкс; ");
		return b.toString();
	}

	public void phase(long n) {
		phase = n;
	}

	/** Главный поток посреди проигрывания или слияния: искусственная ошибка нашего кода ({@code m@N}). */
	public void mainFault(String where) {
		if (fail != null && fail.step.equals("m") && phase >= fail.phase && failDone.compareAndSet(false, true)) {
			throw new IllegalStateException("отладка: искусственная ошибка на главном потоке (" + where + ")");
		}
	}

	/** Шаг пула называется «s1 …», «s2 …», «s3 …»: первое слово — шаг. */
	@Override
	public void beforeTask(String step, int index) throws Exception {
		if (shakeMicros > 0) {
			ThreadLocalRandom r = ThreadLocalRandom.current();
			if (r.nextInt(4) == 0) LockSupport.parkNanos(r.nextLong(shakeMicros * 1000L + 1));
		}
		if (fail != null && step.startsWith(fail.step) && phase >= fail.phase && failDone.compareAndSet(false, true)) {
			throw new IllegalStateException("отладка: искусственная ошибка в рабочем потоке (шаг " + step + ", задача "
				+ index + ")");
		}
		if (hang != null && step.startsWith(hang.step) && phase >= hang.phase && hangDone.compareAndSet(false, true)) {
			long end = System.nanoTime() + hang.millis * 1_000_000L;
			for (long left; (left = end - System.nanoTime()) > 0; ) LockSupport.parkNanos(left);
		}
	}
}
