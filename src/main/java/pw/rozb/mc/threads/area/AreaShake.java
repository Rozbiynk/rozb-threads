package pw.rozb.mc.threads.area;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;

/**
 * Встряска фазы областей — только стенд, свойства JVM, в конфиге её нет:
 * <ul>
 *   <li>{@code -Drozb.threads.debug.shake=200} — тот же ключ, что у встряски фазы трекера ({@code TrackerDebug}): поток
 *       области с вероятностью 1/4 стоит случайное время до 200 мкс у границ замков — взяв область и перед тем, как её
 *       отдать; перед общим замком обработчиков, взяв его и отдав; перед листовыми замками общих структур мира; до и после
 *       точки безопасности; между сущностями и между чанками области;</li>
 *   <li>{@code -Drozb.threads.debug.areaPool=12} — пул фазы областей из стольких потоков, сколько задано (1–64), мимо
 *       конфига и числа ядер: пул больше, чем на рабочем сервере, и больше ядер тестовой машины.</li>
 * </ul>
 * Расписание потоков на настольном ПК не такое, как на виртуальном сервере: без встряски редкая гонка может не проявиться ни в одном прогоне.
 *
 * <p>Без свойства {@link #GLOBAL} — {@code null}, и каждая точка встряски — сравнение статического {@code final} поля с
 * {@code null}, которое JIT выбрасывает. Чистая Java: разбор и паузы проверяются тестами.
 */
public final class AreaShake {
	public static final String PROP = "rozb.threads.debug.shake";
	public static final String POOL_PROP = "rozb.threads.debug.areaPool";
	/** Наибольшая пауза, мкс: больше — уже не встряска, а зависание (сторож фазы — 20 с). */
	static final int MAX_MICROS = 100_000;
	/** Пауза — в одном случае из стольких. */
	static final int ONE_IN = 4;

	/** Встряска мода; {@code null} — выключена (без свойства). */
	public static final AreaShake GLOBAL = parse(System.getProperty(PROP));

	private final int micros;
	private final LongAdder pauses = new LongAdder();
	private final LongAdder calls = new LongAdder();

	AreaShake(int micros) {
		this.micros = micros;
	}

	/** {@code "200"} → встряска до 200 мкс; пусто, не число, ноль или меньше — {@code null}; больше предела — предел. */
	static AreaShake parse(String s) {
		if (s == null || s.isBlank()) return null;
		try {
			int v = Integer.parseInt(s.strip());
			return v <= 0 ? null : new AreaShake(Math.min(v, MAX_MICROS));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** Пул фазы областей из свойства {@link #POOL_PROP} (1–64) или {@code configured}, если свойства нет или оно кривое. */
	public static int pool(String prop, int configured) {
		if (prop == null || prop.isBlank()) return configured;
		try {
			int v = Integer.parseInt(prop.strip());
			return v >= 1 && v <= 64 ? v : configured;
		} catch (NumberFormatException e) {
			return configured;
		}
	}

	public int micros() {
		return micros;
	}

	/** С вероятностью 1/{@link #ONE_IN} постоять случайное время до {@link #micros} мкс. */
	public void pause() {
		calls.increment();
		ThreadLocalRandom r = ThreadLocalRandom.current();
		if (r.nextInt(ONE_IN) != 0) return;
		pauses.increment();
		LockSupport.parkNanos(r.nextLong(micros * 1000L + 1));
	}

	/** Точка встряски в потоке области (листовой замок, граница сущности): другие потоки идут мимо. */
	public static void worker() {
		AreaShake s = GLOBAL;
		if (s != null && Thread.currentThread() instanceof AreaPhase.Worker) s.pause();
	}

	/** Сколько раз встряска стояла и сколько раз её спрашивали — для строки в журнал. */
	public long pauses() {
		return pauses.sum();
	}

	public long calls() {
		return calls.sum();
	}

	/** Строка для журнала и {@code /threads}: что включено. */
	public static String describe(AreaShake s, int pool, boolean poolForced) {
		StringBuilder b = new StringBuilder();
		if (s != null) {
			b.append("встряска до ").append(s.micros).append(" мкс (1 из ").append(ONE_IN).append(", пауз ").append(s.pauses())
				.append(" из ").append(s.calls()).append(')');
		}
		if (poolForced) {
			if (b.length() > 0) b.append("; ");
			b.append("пул областей ").append(pool).append(" из свойства ").append(POOL_PROP);
		}
		return b.length() == 0 ? null : b.toString();
	}
}
