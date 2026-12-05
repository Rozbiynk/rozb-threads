package pw.rozb.mc.threads;

/**
 * Кэш состояния естественного спавна одного мира (этап 0, п. 0.7): {@code NaturalSpawner.createState} обходит все
 * сущности мира, а между пересчётами тик переиспользует прошлое состояние. Чистая Java без классов Minecraft: тип
 * состояния — параметр, часы — номер тика сервера и игровое время мира.
 *
 * <p>Переиспользовать можно, только если прошлый вызов был ровно на предыдущем тике сервера и игровое время мира
 * сдвинулось ровно на 1, — иначе (первый вызов, {@code /tick freeze}, {@code step}, пропуск тиков) пересчёт. Без
 * этого после паузы спавн шёл бы по счётчикам, снятым до неё. Период 1 — пересчёт на каждом тике, как в ваниле.
 *
 * <p>Не потокобезопасен: зовётся только из тика своего мира (главный поток).
 */
public final class CreateStateCache<S> {
	/** Что сделать на этом тике. */
	public enum Decision {
		/** Взять прошлое состояние. */
		REUSE,
		/** Пересчитать: истёк период. */
		PERIOD,
		/** Пересчитать: состояния ещё нет (первый тик мира или прошлый пересчёт упал). */
		FIRST,
		/** Пересчитать: тики шли не подряд (пауза, шаг, пропуск) или игровое время сдвинулось не на 1. */
		GAP;

		public boolean recompute() {
			return this != REUSE;
		}
	}

	private final int period;
	private S state;
	private long lastServerTick;
	private long lastGameTime;
	/** Сколько тиков подряд уже взято из кэша после последнего пересчёта. */
	private int reused;

	public CreateStateCache(int periodTicks) {
		if (periodTicks < 1) throw new IllegalArgumentException("период меньше 1: " + periodTicks);
		this.period = periodTicks;
	}

	public int period() {
		return period;
	}

	/**
	 * Решить, пересчитывать ли состояние на этом тике, и записать тик в учёт. При {@link Decision#REUSE} состояние
	 * берётся из {@link #state()}, иначе вызывающий пересчитывает и кладёт результат в {@link #put}. До {@code put}
	 * кэш пуст: если пересчёт бросит исключение, следующий тик снова пересчитает.
	 */
	public Decision decide(long serverTick, long gameTime) {
		Decision d;
		if (state == null) d = Decision.FIRST;
		else if (serverTick != lastServerTick + 1 || gameTime != lastGameTime + 1) d = Decision.GAP;
		else if (reused + 1 >= period) d = Decision.PERIOD;
		else d = Decision.REUSE;
		lastServerTick = serverTick;
		lastGameTime = gameTime;
		if (d == Decision.REUSE) {
			reused++;
		} else {
			reused = 0;
			state = null;
		}
		return d;
	}

	/** Состояние для {@link Decision#REUSE}; null — кэш пуст. */
	public S state() {
		return state;
	}

	/** Положить свежепересчитанное состояние. */
	public void put(S fresh) {
		state = fresh;
	}
}
