package pw.rozb.mc.threads.tracker;

import pw.rozb.mc.threads.ThreadsConfig;

import java.util.Locale;

/**
 * Учёт фазы трекера (этап 1) для сводки: состояние этапа, режим, типы полей трекера, счётчики пар и трекеров за тик,
 * проверка инвариантов. Пишет главный поток (кроме отметки при старте), читает кто угодно; один писатель, поэтому
 * {@code volatile} без атомарных операций. Чистая Java.
 */
public final class TrackerStats {
	/** Состояние этапа. */
	public enum State {
		/** {@code stages.tracker = false}: миксины трекера не ставятся вовсе. */
		OFF,
		/** Этап включён, проверки при старте сервера ещё не было. */
		PENDING,
		VMP_ABSENT,
		/** VMP есть, но его трекер выключен ({@code use_optimized_entity_tracking=false}). */
		VMP_TRACKING_OFF,
		VMP_VERSION,
		NOT_APPLIED,
		ACTIVE,
		/** Ошибка или таймаут в параллельной части: до перезапуска — исходный путь VMP. */
		FAILED;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return switch (this) {
				case OFF -> "выключен в конфиге";
				case PENDING -> "ещё не проверен";
				case VMP_ABSENT -> "VMP не найден";
				case VMP_TRACKING_OFF -> "трекер VMP выключен в его конфиге";
				case VMP_VERSION -> "другая версия VMP";
				case NOT_APPLIED -> "миксин не применился";
				case ACTIVE -> "работает";
				case FAILED -> "выключен после ошибки";
			};
		}
	}

	/**
	 * Неизменяемый снимок для {@code ThreadsStatus}. Суммы — с запуска сервера, {@code last*} — последний тик с пулом.
	 * {@code trackerPool} — ключ конфига; {@code poolTick}, {@code poolStep0} — что из него (или из свойств JVM стенда)
	 * вышло: тик трекеров зоны и обход шага 0 в пуле. {@code dispatch} — раздача шагов пулу ({@link PoolSteps}).
	 */
	public record Snapshot(State state, ThreadsConfig.TrackerMode mode, int pool, String reason, String entityMapType,
			String seenByType, long ticks, long parallelTicks, long smallTicks, long players, long pairs, long ticked,
			long flips, long removes, long staged, long busySum, long steps, int lastPlayers, int lastPairs, int lastTicked,
			int lastFlips, int lastRemoves, int lastStaged, int lastBusy, long checks, long checkedPairs, long violations, long lag,
			long vmpGhosts, int quarantine, boolean trackerPool, boolean poolTick, boolean poolStep0, PoolSteps.Snapshot dispatch) {
		public static final Snapshot NONE = new Snapshot(State.OFF, ThreadsConfig.TrackerMode.COMPUTE, 0, "", "", "",
			0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, false, false, PoolSteps.Snapshot.NONE);

		/** Среднее число занятых потоков (с главным) на параллельный шаг. */
		public double avgBusy() {
			return steps == 0 ? 0 : busySum / (double) steps;
		}

		/** Среднее за параллельный тик. */
		public double perTick(long sum) {
			return parallelTicks == 0 ? 0 : sum / (double) parallelTicks;
		}
	}

	private volatile State state = State.OFF;
	private volatile ThreadsConfig.TrackerMode mode = ThreadsConfig.TrackerMode.COMPUTE;
	private volatile int pool;
	private volatile String reason = "";
	private volatile String entityMapType = "";
	private volatile String seenByType = "";
	private volatile long ticks, parallelTicks, smallTicks;
	private volatile long players, pairs, ticked, flips, removes, staged, busySum, steps;
	private volatile int lastPlayers, lastPairs, lastTicked, lastFlips, lastRemoves, lastStaged, lastBusy;
	private volatile long checks, checkedPairs, violations, lag, vmpGhosts;
	private volatile int quarantine;
	private volatile boolean trackerPool, poolTick, poolStep0;
	private final PoolSteps poolSteps = new PoolSteps();

	/** Выключатель и параметры из конфига; один раз при старте мода. */
	public void configure(boolean on, ThreadsConfig.TrackerMode m, int poolThreads) {
		mode = m;
		pool = poolThreads;
		state = on ? State.PENDING : State.OFF;
	}

	/** Ключ {@code trackerPool} и что включено: тик трекеров в пуле, обход шага 0 в пуле. Один раз при старте мода. */
	public void pooling(boolean configKey, boolean tick, boolean step0) {
		trackerPool = configKey;
		poolTick = tick;
		poolStep0 = step0;
	}

	public boolean trackerPool() {
		return trackerPool;
	}

	public State state() {
		return state;
	}

	public ThreadsConfig.TrackerMode mode() {
		return mode;
	}

	public String reason() {
		return reason;
	}

	/** Сменить состояние; {@code why} — одна строка без содержимого игровых данных. */
	public void state(State s, String why) {
		state = s;
		reason = why == null ? "" : why.length() > 300 ? why.substring(0, 300) + "…" : why;
	}

	public void types(String entityMap, String seenBy) {
		entityMapType = entityMap == null ? "" : entityMap;
		seenByType = seenBy == null ? "" : seenBy;
	}

	public boolean typesKnown() {
		return !entityMapType.isEmpty() && !seenByType.isEmpty();
	}

	/** Сколько тиков фазы прошло параллельно (номер фазы для отладки стенда). */
	public long parallelTicks() {
		return parallelTicks;
	}

	/** Тик фазы любым путём. */
	public void tick() {
		ticks++;
	}

	/** Тик, отданный исходному пути VMP, потому что работы мало (меньше порога пар). */
	public void small() {
		smallTicks++;
	}

	/**
	 * Итог параллельного тика: игроков, пар «игрок — трекер зоны», тиков трекеров ({@code sendChanges}), смен
	 * видимости (вызовов {@code updatePlayer} с изменением), снятий, трекеров в staging.
	 */
	public void parallel(int players, int pairs, int ticked, int flips, int removes, int staged) {
		parallelTicks++;
		this.players += players;
		this.pairs += pairs;
		this.ticked += ticked;
		this.flips += flips;
		this.removes += removes;
		this.staged += staged;
		lastStaged = staged;
		lastPlayers = players;
		lastPairs = pairs;
		lastTicked = ticked;
		lastFlips = flips;
		lastRemoves = removes;
	}

	/** Параллельный шаг: сколько потоков (с главным) выполнили хоть один кусок. */
	public void step(int busy) {
		steps++;
		busySum += busy;
		lastBusy = busy;
	}

	/** Раздача шагов пулу: куски, доля главного, ожидание, задержка до первого рабочего. */
	public PoolSteps poolSteps() {
		return poolSteps;
	}

	/** Итог проверки инвариантов: пар, нарушений, отставания VMP, призраков VMP (пары, не тики: держатся, пока не разрешатся). */
	public void checked(long pairsChecked, long violationsFound, long lagFound, long vmpGhostsFound) {
		checks++;
		vmpGhosts += vmpGhostsFound;
		checkedPairs += pairsChecked;
		violations += violationsFound;
		lag += lagFound;
	}

	public void quarantine(int n) {
		quarantine = n;
	}

	public Snapshot snapshot() {
		return new Snapshot(state, mode, pool, reason, entityMapType, seenByType, ticks, parallelTicks, smallTicks,
			players, pairs, ticked, flips, removes, staged, busySum, steps, lastPlayers, lastPairs, lastTicked, lastFlips,
			lastRemoves, lastStaged, lastBusy, checks, checkedPairs, violations, lag, vmpGhosts, quarantine, trackerPool, poolTick,
			poolStep0, poolSteps.snapshot());
	}
}
