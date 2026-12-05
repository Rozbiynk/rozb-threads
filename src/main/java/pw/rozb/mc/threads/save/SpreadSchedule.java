package pw.rozb.mc.threads.save;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;

/**
 * Расписание прохода со сроком : набор ключей (позиции чанков) раздаётся порциями так, чтобы к сроку
 * разошёлся весь и равномерно по времени. Чистая Java без классов Minecraft — проверяется юнит-тестами; время — в
 * наносекундах ({@code System.nanoTime}), сравнения через разность.
 *
 * <p>Порция считается от того, что осталось, на оставшееся время: к долгу {@code owed} (ключи, которые по расписанию
 * уже положено отдать) прибавляется доля ещё не положенных, равная доле прошедшего с прошлого шага времени в
 * оставшемся до срока. Поэтому добавленные по ходу ключи делят оставшееся время с прочими, а недобранное из-за бюджета
 * тика остаётся долгом и уходит следующими порциями. С наступлением срока отдаётся всё, что осталось. Пауза
 * ({@link #pause}, запись выключена {@code /save-off}) сдвигает срок и отсчёт на своё время.
 *
 * <p>Не потокобезопасно: зовёт один главный поток.
 */
public final class SpreadSchedule {
	/** Запас последней порции: столько расписания (по средней скорости) может прийтись на шаг у срока без опоздания. */
	public static final long GRACE_NANOS = 1_000_000_000L;

	private final LongLinkedOpenHashSet queue = new LongLinkedOpenHashSet();
	private final long start;
	private long deadline;
	private long last;
	/** Сколько проход простоял на паузе ({@link #pause}); срок сдвинут на столько же. */
	private long paused;
	private double owed;
	private int added;

	/** {@code durationNanos} — срок от {@code startNanos}; не меньше 1 нс. */
	public SpreadSchedule(long startNanos, long durationNanos) {
		if (durationNanos <= 0) throw new IllegalArgumentException("срок должен быть больше нуля: " + durationNanos);
		this.start = startNanos;
		this.deadline = startNanos + durationNanos;
		this.last = startNanos;
	}

	/** Добавить ключ в конец набора; уже стоящий в наборе не дублируется ({@code false}). */
	public boolean add(long key) {
		if (!queue.add(key)) return false;
		added++;
		return true;
	}

	public int remaining() {
		return queue.size();
	}

	public boolean isEmpty() {
		return queue.isEmpty();
	}

	/** Сколько ключей побывало в наборе (с добавленными по ходу). */
	public int added() {
		return added;
	}

	public long start() {
		return start;
	}

	public long deadline() {
		return deadline;
	}

	/** Суммарная пауза ({@link #pause}), нс. */
	public long pausedNanos() {
		return paused;
	}

	/**
	 * Проход стоял {@code nanos} (запись была выключена, {@code /save-off}): срок и отсчёт расписания сдвигаются на это
	 * время — оставшееся делится на тот же остаток срока, что был до паузы, и простой не считается опозданием.
	 */
	public void pause(long nanos) {
		if (nanos <= 0) return;
		deadline += nanos;
		last += nanos;
		paused += nanos;
	}

	/** Срок наступил. */
	public boolean overdue(long nowNanos) {
		return nowNanos - deadline >= 0;
	}

	/**
	 * Сколько ключей взять сейчас ({@link #poll} столько раз), чтобы идти по расписанию; со сроком — все оставшиеся.
	 * Взятых меньше (кончился бюджет тика) — недобор остаётся долгом и войдёт в следующие порции.
	 */
	public int due(long nowNanos) {
		int rem = queue.size();
		if (rem == 0) return 0;
		if (overdue(nowNanos)) return rem;
		long dt = nowNanos - last;
		if (dt > 0) {
			owed += (rem - owed) * ((double) dt / (deadline - last));
			last = nowNanos;
		}
		if (owed > rem) owed = rem;
		// поправка на ошибку округления: долг 2,9999999 — это три ключа
		return (int) Math.min(rem, Math.floor(owed + 1e-9));
	}

	/** Следующий ключ по порядку набора; он считается отданным. Набор не пуст. */
	public long poll() {
		long key = queue.removeFirstLong();
		owed = Math.max(0, owed - 1);
		return key;
	}

	/**
	 * Опоздание к сроку: сколько ключей из оставшихся сверх того, что расписание по средней скорости отводит на
	 * {@link #GRACE_NANOS} перед сроком. Больше нуля — проход не успел (тики не шли или не хватало бюджета), и остаток
	 * пишется разом. До срока — 0.
	 */
	public int lateAt(long nowNanos) {
		if (!overdue(nowNanos)) return 0;
		// средняя скорость — по сроку без пауз
		long span = deadline - start - paused;
		long allowance = (long) Math.ceil((double) added * Math.min(GRACE_NANOS, span) / span);
		return (int) Math.max(0, queue.size() - allowance);
	}
}
