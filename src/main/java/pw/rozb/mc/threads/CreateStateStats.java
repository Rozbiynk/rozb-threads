package pw.rozb.mc.threads;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Учёт кэша {@code createState} для сводки: применился ли миксин, выключатель, период и счётчики с запуска.
 * Пишет главный поток (тик мира) и загрузчик миксинов, читает кто угодно. Чистая Java.
 */
public final class CreateStateStats {
	/**
	 * Фаза {@link PhaseTimer}: время самого {@code createState} (пересчёт, а при выключенном кэше — каждый вызов).
	 * Обе фазы пишутся по мирам: к имени через пробел добавляется путь измерения ({@code createState overworld}).
	 */
	public static final String PHASE_RECOMPUTE = "createState";
	/** Фаза {@link PhaseTimer}: тик, взявший состояние из кэша (время — только сама выдача). */
	public static final String PHASE_REUSE = "createState.кэш";

	/** Применился ли миксин в {@code ServerChunkCache.tickChunks}. */
	public enum Mark {
		/** Обработчик ещё ни разу не вызывался (до первого тика миров). */
		PENDING,
		APPLIED,
		NOT_APPLIED;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return switch (this) {
				case PENDING -> "ещё не проверен";
				case APPLIED -> "применился";
				case NOT_APPLIED -> "не применился";
			};
		}
	}

	/** Неизменяемый снимок для {@link ThreadsStatus}. */
	public record Snapshot(Mark mark, long recomputes, long reuses, long unscheduled) {
		public static final Snapshot NONE = new Snapshot(Mark.PENDING, 0, 0, 0);
	}

	private volatile Mark mark = Mark.PENDING;
	private volatile boolean enabled;
	private volatile int period = 1;
	private final AtomicLong recomputes = new AtomicLong();
	private final AtomicLong reuses = new AtomicLong();
	private final AtomicLong unscheduled = new AtomicLong();

	/** Выключатель и период из конфига; вызывается один раз при старте мода. */
	public void configure(boolean on, int periodTicks) {
		if (periodTicks < 1) throw new IllegalArgumentException("период меньше 1: " + periodTicks);
		this.period = periodTicks;
		this.enabled = on;
	}

	/** Кэш включён в конфиге и миксин применился. */
	public boolean enabled() {
		return enabled && mark != Mark.NOT_APPLIED;
	}

	public boolean configuredOn() {
		return enabled;
	}

	public int period() {
		return period;
	}

	public Mark mark() {
		return mark;
	}

	public void mark(Mark m) {
		mark = m;
	}

	/**
	 * Обработчик миксина вызван — миксин точно применился. Возвращает true на первом таком вызове (или если до него
	 * отметка была «не применился» по таймауту), чтобы вызывающий написал об этом в лог один раз.
	 */
	public boolean seen() {
		if (mark == Mark.APPLIED) return false;
		mark = Mark.APPLIED;
		return true;
	}

	/** Учесть решение тика; {@code GAP} и {@code FIRST} — пересчёт вне очереди. */
	public void count(CreateStateCache.Decision d) {
		switch (d) {
			case REUSE -> reuses.incrementAndGet();
			case PERIOD -> recomputes.incrementAndGet();
			case FIRST, GAP -> {
				recomputes.incrementAndGet();
				unscheduled.incrementAndGet();
			}
		}
	}

	public Snapshot snapshot() {
		return new Snapshot(mark, recomputes.get(), reuses.get(), unscheduled.get());
	}
}
