package pw.rozb.mc.threads;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Учёт кэша прав Axiom для сводки: есть ли Axiom и применился ли миксин, выключатель, подписка на LuckPerms и
 * счётчики с запуска. Пишут главный поток, пул событий LuckPerms и загрузчик миксинов, читает кто угодно. Чистая Java.
 */
public final class AxiomPermStats {
	/** Фаза {@link PhaseTimer}: одна настоящая проверка прав игрока (при выключенном кэше — каждая). */
	public static final String PHASE_CHECK = "axiomPerm";
	/** Фаза {@link PhaseTimer}: проверка, взятая из кэша (время — поиск в кэше и проверка оператора). */
	public static final String PHASE_HIT = "axiomPerm.кэш";
	/** Фаза {@link PhaseTimer}: весь обработчик конца тика Axiom — все онлайн-игроки за один тик. */
	public static final String PHASE_TICK = "axiom.тик";
	/** Срок жизни результата. Не настройка: запаздывание отзыва права до секунды — решение владельца. */
	public static final long TTL_MILLIS = 1000;

	/** Применился ли миксин в {@code AxiomServer}. */
	public enum Mark {
		/** Ещё не известно (до загрузки класса Axiom). */
		PENDING,
		APPLIED,
		NOT_APPLIED,
		/** Мода Axiom на сервере нет — правки нет, всё остальное работает. */
		ABSENT;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return switch (this) {
				case PENDING -> "миксин ещё не проверен";
				case APPLIED -> "миксин применился";
				case NOT_APPLIED -> "миксин не применился";
				case ABSENT -> "Axiom не найден";
			};
		}
	}

	/** Неизменяемый снимок для {@link ThreadsStatus}. */
	public record Snapshot(Mark mark, boolean luckPerms, long checks, long hits, long playerResets, long allResets,
			long discarded, long verified, long mismatches, long mismatchMaxAgeMs) {
		public static final Snapshot NONE = new Snapshot(Mark.PENDING, false, 0, 0, 0, 0, 0, 0, 0, 0);
	}

	private volatile Mark mark = Mark.PENDING;
	private volatile boolean enabled;
	private volatile boolean luckPerms;
	private final AtomicLong checks = new AtomicLong();
	private final AtomicLong hits = new AtomicLong();
	private final AtomicLong playerResets = new AtomicLong();
	private final AtomicLong allResets = new AtomicLong();
	private final AtomicLong discarded = new AtomicLong();
	private final AtomicLong verified = new AtomicLong();
	private final AtomicLong mismatches = new AtomicLong();
	private final AtomicLong mismatchMaxAgeMs = new AtomicLong();

	/** Выключатель из конфига; вызывается один раз при старте мода. */
	public void configure(boolean on) {
		this.enabled = on;
	}

	/** Кэш включён в конфиге и миксин применился. */
	public boolean enabled() {
		return enabled && mark == Mark.APPLIED;
	}

	public boolean configuredOn() {
		return enabled;
	}

	public Mark mark() {
		return mark;
	}

	public void mark(Mark m) {
		mark = m;
	}

	/** Поставить отметку, только если ещё ничего не решено (загрузчик миксинов мог решить раньше). */
	public void markIfPending(Mark m) {
		if (mark == Mark.PENDING) mark = m;
	}

	public boolean luckPerms() {
		return luckPerms;
	}

	public void luckPerms(boolean subscribed) {
		luckPerms = subscribed;
	}

	public void check() {
		checks.incrementAndGet();
	}

	public void hit() {
		hits.incrementAndGet();
	}

	public void playerReset() {
		playerResets.incrementAndGet();
	}

	public void allReset() {
		allResets.incrementAndGet();
	}

	/** Результат проверки не положен в кэш: игрока сбросили, пока она шла. */
	public void discarded() {
		discarded.incrementAndGet();
	}

	/** Сверка (только на стенде): кэш сравнён с настоящей проверкой; {@code ageMs} — возраст записи кэша. */
	public void verified(boolean same, long ageMs) {
		verified.incrementAndGet();
		if (same) return;
		mismatches.incrementAndGet();
		mismatchMaxAgeMs.accumulateAndGet(ageMs, Math::max);
	}

	public Snapshot snapshot() {
		return new Snapshot(mark, luckPerms, checks.get(), hits.get(), playerResets.get(), allResets.get(),
			discarded.get(), verified.get(), mismatches.get(), mismatchMaxAgeMs.get());
	}
}
