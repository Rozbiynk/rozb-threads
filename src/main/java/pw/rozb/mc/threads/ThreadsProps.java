package pw.rozb.mc.threads;

/**
 * Единый реестр системных свойств JVM ({@code -Drozb.threads.*}) для отладки, стендов и тонкой настройки.
 * Хранит имена ключей и безопасный разбор в одном месте, чтобы свойства не расползались по пакетам.
 */
public final class ThreadsProps {
	public static final String AXIOM_VERIFY = "rozb.threads.axiomVerify";
	public static final String AREA_SERIAL = "rozb.threads.area.serial";
	public static final String DEBUG_AREA_POOL = "rozb.threads.debug.areaPool";
	public static final String VERBOSE_LOGS = "rozb.threads.verboseLogs";

	// ---- фаза областей (area)
	public static final String AREA_TIMEOUT_MS = "rozb.threads.area.timeoutMs";
	public static final String AREA_MAIN_REASONS = "rozb.threads.area.mainReasons";
	public static final String AREA_GLOBAL_MOB_CAP = "rozb.threads.area.globalMobCap";
	public static final String AREA_FAST_LAYOUTS = "rozb.threads.area.fastLayouts";
	public static final String AREA_LAYOUT_CHECK = "rozb.threads.area.layoutCheck";
	public static final String AREA_SPAWN_CAP_SKIP = "rozb.threads.area.spawnCapSkip";
	public static final String AREA_SPAWN_SKIP_CHECK = "rozb.threads.area.spawnSkipCheck";
	public static final String AREA_ORDER_BY_TIME = "rozb.threads.area.areaOrderByTime";
	/** @deprecated С 0.1.22 нет второго прохода проверки скорости. */
	@Deprecated
	public static final String AREA_SPEED_CHECK = "rozb.threads.area.speedCheck";
	public static final String AREA_INVARIANTS_POI_EVERY = "rozb.threads.area.invariants.poiEvery";
	public static final String PARALLEL_MOB_COUNT = "rozb.threads.parallelMobCount";
	public static final String CHECK_MOB_COUNT = "rozb.threads.checkMobCount";

	// ---- фаза трекера (tracker)
	public static final String TRACKER_TIMEOUT_MS = "rozb.threads.tracker.timeoutMs";
	public static final String TRACKER_MIN_PAIRS = "rozb.threads.tracker.minPairs";
	public static final String TRACKER_STRICT_VMP_VERSION = "rozb.threads.tracker.strictVmpVersion";
	public static final String TRACKER_SPIN_MICROS = "rozb.threads.tracker.spinMicros";
	public static final String TRACKER_POOL_SEND_DIRECT = "rozb.threads.tracker.poolSendDirect";
	public static final String TRACKER_STEP0_FROM = "rozb.threads.tracker.step0From";
	public static final String TRACKER_SOFT_CHECK_PERIOD = "rozb.threads.tracker.softCheckPeriod";
	public static final String TRACKER_POOL_TICK = "rozb.threads.tracker.poolTick";
	public static final String TRACKER_POOL_STEP0 = "rozb.threads.tracker.poolStep0";

	// ---- отладка стенда
	public static final String DEBUG_INVARIANT_FAULT = "rozb.threads.debug.invariantFault";
	public static final String DEBUG_TRACKER_FAIL = "rozb.threads.debug.trackerFail";
	public static final String DEBUG_TRACKER_HANG = "rozb.threads.debug.trackerHang";
	public static final String DEBUG_SHAKE = "rozb.threads.debug.shake";

	private ThreadsProps() {
	}

	public static boolean flag(String key) {
		return Boolean.getBoolean(key);
	}

	public static boolean flagDefaultTrue(String key) {
		return !"false".equals(System.getProperty(key));
	}

	public static int intVal(String key, int def) {
		return Integer.getInteger(key, def);
	}

	public static long longVal(String key, long def) {
		return Long.getLong(key, def);
	}
}
