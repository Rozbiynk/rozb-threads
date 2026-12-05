package pw.rozb.mc.threads.area;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Значения из команд, NBT и модов, которые помещаются в замок 3×3 (строка
 * «Значения из команд и NBT»): {@code follow_range} моба и {@code SpawnRange}
 * спавнера. Больше предела — ограничивается, в журнал — одна строка на тип. В выживании без админа такого не бывает:
 * ванильный наибольший {@code follow_range} — у гаста (100 и бонус спавна до 11,5 %), {@code SpawnRange} — 4.
 *
 * <p>Пока этап не включён ({@link #configure} не звали), пределов нет. Чистая Java.
 */
public final class AreaRanges {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	/**
	 * Запас замка для {@code follow_range}, блоков. Дальние выборки моб делает в ИИ, со своего места внутри области
	 * ({@link AreaSpeed}): выборка сущностей по коробке {@code follow} читает секции до {@code follow + 2} от края коробки
	 * моба (ширина до 4 у гаста), луч видимости и узлы пути — до {@code follow + 2}. Запись в найденных (цель, тревога
	 * зомби-пиглинов) — внутри той же коробки. 8 блоков — с избытком; при области 8 предел 120 больше ванильных 111,5.
	 */
	static final int FOLLOW_RESERVE = 8;

	private static volatile double followRange = Double.POSITIVE_INFINITY;
	private static volatile int spawnRange = Integer.MAX_VALUE;
	/** Что уже попало в журнал: ключ — величина и тип ({@code follow_range minecraft:zombie}). */
	private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

	private AreaRanges() {
	}

	/** Этап включён: пределы под область {@code areaSize} чанков. Зовёт мод при запуске, до загрузки миров. */
	public static void configure(int areaSize) {
		followRange = followRangeLimit(areaSize);
		spawnRange = spawnRangeLimit(areaSize);
	}

	/** Этап не включился (проверка при старте): пределов нет. */
	public static void off() {
		followRange = Double.POSITIVE_INFINITY;
		spawnRange = Integer.MAX_VALUE;
	}

	/** Наибольший {@code follow_range} при области {@code areaSize}: 120 при 8, 56 при 4. */
	static double followRangeLimit(int areaSize) {
		int lock = 16 * areaSize;
		return Math.max(lock / 4, lock - FOLLOW_RESERVE);
	}

	/**
	 * Наибольший {@code SpawnRange} спавнера при области {@code areaSize}: столько же, сколько сущность может пройти за
	 * тик ({@link AreaSpeed#limit}, 80 при области 8). Спавнер ставит моба в ±{@code SpawnRange} от себя и считает соседей
	 * в коробке того же размера; дальше идут проверки места, {@code finalizeSpawn} и появление — запас 48, как у скорости.
	 */
	static int spawnRangeLimit(int areaSize) {
		return (int) AreaSpeed.limit(areaSize);
	}

	/** Текущий предел {@code follow_range} (бесконечность — этап не включён). */
	public static double followRange() {
		return followRange;
	}

	/** Текущий предел {@code SpawnRange} ({@code Integer.MAX_VALUE} — этап не включён). */
	public static int spawnRange() {
		return spawnRange;
	}

	/** Значение {@code follow_range} в пределе; приходит уже после ванильной проверки атрибута (0…2048, не-числа нет). */
	public static double clampFollowRange(double value) {
		double limit = followRange;
		return value > limit ? limit : value;
	}

	/** {@code SpawnRange} в пределе по модулю: отрицательное значение ваниль понимает как такое же по модулю. */
	public static int clampSpawnRange(int value) {
		int limit = spawnRange;
		return Math.max(-limit, Math.min(limit, value));
	}

	/** Первая встреча ключа — писать строку в журнал; дальше для него {@code false}. Из любого потока. */
	public static boolean firstTime(String key) {
		return LOGGED.add(key);
	}

	/** {@code follow_range} сущности типа {@code type} упёрся в предел: строка в журнал, одна на тип. */
	public static void followRangeClamped(String type, double raw, double limit) {
		if (!firstTime("follow_range " + type)) return;
		LOG.warn("rozb-threads: follow_range у {} — {} (из NBT, команды или мода), больше того, что помещается в замок 3×3; "
			+ "ограничено до {}. Дальше для этого типа не пишется", type, raw, limit);
	}

	/** {@code SpawnRange} спавнера ({@code owner} — блок или вагонетка) ограничен при загрузке: строка в журнал, одна на вид. */
	public static void spawnRangeClamped(String owner, int raw, int limit) {
		if (!firstTime("SpawnRange " + owner)) return;
		LOG.warn("rozb-threads: SpawnRange у спавнера ({}) — {}, больше того, что помещается в замок 3×3; ограничено до {}. "
			+ "Дальше для спавнеров этого вида не пишется", owner, raw, limit);
	}

	/** Для тестов: забыть, что писалось, и снять пределы. */
	static void reset() {
		LOGGED.clear();
		off();
	}
}
