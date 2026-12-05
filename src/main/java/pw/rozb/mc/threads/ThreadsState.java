package pw.rozb.mc.threads;

import pw.rozb.mc.threads.tracker.TrackerStats;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Общее состояние мода: снимок для сводки ({@link ThreadsStatus}, публикуется атомарно), учёт времени фаз и
 * нарушений. Всё читается из любого потока.
 */
public final class ThreadsState {
	private static final AtomicReference<ThreadsStatus> STATUS = new AtomicReference<>();
	private static final PhaseTimer TIMER = new PhaseTimer();
	private static final ViolationLog VIOLATIONS = new ViolationLog();
	private static final CreateStateStats CREATE_STATE = new CreateStateStats();
	private static final AxiomPermStats AXIOM_PERM = new AxiomPermStats();
	private static final TrackerStats TRACKER = new TrackerStats();

	private static volatile boolean statsOnly;

	private ThreadsState() {
	}

	/** Режим «только статистика» ({@code "statsOnly": true}): мод в тик не вмешивается; ставит мод при запуске. */
	public static boolean statsOnly() {
		return statsOnly;
	}

	public static void statsOnly(boolean on) {
		statsOnly = on;
	}

	public static PhaseTimer timer() {
		return TIMER;
	}

	public static ViolationLog violations() {
		return VIOLATIONS;
	}

	/** Кэш {@code createState} (этап 0, п. 0.7): выключатель, отметка миксина, счётчики. */
	public static CreateStateStats createState() {
		return CREATE_STATE;
	}

	/** Кэш прав Axiom (этап 0, п. 0.8): выключатель, отметка миксина, счётчики. */
	public static AxiomPermStats axiomPerm() {
		return AXIOM_PERM;
	}

	/** Фаза трекера (этап 1): состояние, режим, счётчики, проверка инвариантов. */
	public static TrackerStats tracker() {
		return TRACKER;
	}

	/** Последний опубликованный снимок; null — мод ещё не инициализирован. */
	public static ThreadsStatus status() {
		return STATUS.get();
	}

	public static void publish(ThreadsStatus s) {
		STATUS.set(s);
	}

	/** Пересобрать снимок из живых данных (таймер, нарушения, кэши createState и прав Axiom, фаза трекера, исправления VMP) и опубликовать. Вызывается фоновым потоком раз в секунду. */
	public static void refresh() {
		ThreadsStatus cur = STATUS.get();
		if (cur == null) return;
		ThreadsStatus next = cur.withLive(TIMER.snapshot(), VIOLATIONS.count(), VIOLATIONS.recent(),
			CREATE_STATE.snapshot(), AXIOM_PERM.snapshot(), TRACKER.snapshot(), VmpFixes.snapshot(), System.currentTimeMillis());
		STATUS.compareAndSet(cur, next);
	}
}
