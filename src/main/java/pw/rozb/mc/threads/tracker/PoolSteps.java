package pw.rozb.mc.threads.tracker;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Раздача шагов фазы трекера пулу ({@link TrackerPool.StepResult}) — по видам шагов, суммы с запуска: шагов, кусков,
 * задач, кусков главного потока, времени главного в своей доле и на барьере, задержки до первого куска рабочего. По ним
 * видно, делит ли пул работу или главный делает её почти всю сам (рабочие просыпаются позже, чем кончается шаг). Пишет
 * главный поток, читает кто угодно ({@link AtomicLongArray}: без разрыва {@code long}). Чистая Java.
 */
public final class PoolSteps {
	/** Вид шага: обход шага 0, шаг 1 по игрокам, тик трекеров (compute с пулом и шаг 2 full), пары (шаг 3 full). */
	public enum Kind {
		STEP0("шаг 0"), STEP1("шаг 1"), TICK("тик трекеров"), PAIRS("пары");

		final String ru;

		Kind(String ru) {
			this.ru = ru;
		}
	}

	private static final int STEPS = 0, CHUNKS = 1, ITEMS = 2, MAIN_CHUNKS = 3, MAIN_NANOS = 4, WAIT_NANOS = 5,
		WAKE_NANOS = 6, WAKES = 7, FIELDS = 8;
	private static final Kind[] KINDS = Kind.values();

	private final AtomicLongArray v = new AtomicLongArray(KINDS.length * FIELDS);

	/** Итог одного шага (главный поток). Пустые шаги ({@code chunks == 0}) не считаются. */
	public void record(Kind k, int chunks, int items, int mainChunks, long mainNanos, long waitNanos, long wakeNanos) {
		if (chunks <= 0) return;
		int b = k.ordinal() * FIELDS;
		add(b + STEPS, 1);
		add(b + CHUNKS, chunks);
		add(b + ITEMS, items);
		add(b + MAIN_CHUNKS, mainChunks);
		add(b + MAIN_NANOS, mainNanos);
		add(b + WAIT_NANOS, waitNanos);
		if (wakeNanos >= 0) {
			add(b + WAKE_NANOS, wakeNanos);
			add(b + WAKES, 1);
		}
	}

	private void add(int i, long d) {
		v.set(i, v.get(i) + d);
	}

	public Snapshot snapshot() {
		long[] a = new long[v.length()];
		for (int i = 0; i < a.length; i++) a[i] = v.get(i);
		return new Snapshot(a);
	}

	/** Неизменяемый снимок; {@link #line()} — строка сводки. */
	public record Snapshot(long[] values) {
		public static final Snapshot NONE = new Snapshot(new long[KINDS.length * FIELDS]);

		private long get(Kind k, int f) {
			return values[k.ordinal() * FIELDS + f];
		}

		public long steps(Kind k) {
			return get(k, STEPS);
		}

		/** Средний размер куска (задач). */
		public double chunk(Kind k) {
			long c = get(k, CHUNKS);
			return c == 0 ? 0 : get(k, ITEMS) / (double) c;
		}

		/** Кусков за шаг в среднем. */
		public double chunksPerStep(Kind k) {
			long s = steps(k);
			return s == 0 ? 0 : get(k, CHUNKS) / (double) s;
		}

		/** Доля кусков, взятых главным потоком. */
		public double mainShare(Kind k) {
			long c = get(k, CHUNKS);
			return c == 0 ? 0 : get(k, MAIN_CHUNKS) / (double) c;
		}

		/** Время главного в своей доле за шаг, мс. */
		public double mainMs(Kind k) {
			long s = steps(k);
			return s == 0 ? 0 : get(k, MAIN_NANOS) / (double) s / 1e6;
		}

		/** Ожидание барьера за шаг, мс. */
		public double waitMs(Kind k) {
			long s = steps(k);
			return s == 0 ? 0 : get(k, WAIT_NANOS) / (double) s / 1e6;
		}

		/** Задержка до первого куска рабочего, мс (по шагам, где рабочий взял кусок); {@code -1} — ни разу. */
		public double wakeMs(Kind k) {
			long w = get(k, WAKES);
			return w == 0 ? -1 : get(k, WAKE_NANOS) / (double) w / 1e6;
		}

		/** Шаги, где рабочие не взяли ни одного куска (всё сделал главный). */
		public long mainOnlySteps(Kind k) {
			return steps(k) - get(k, WAKES);
		}

		public boolean any() {
			for (Kind k : KINDS) if (steps(k) > 0) return true;
			return false;
		}

		/**
		 * Строка сводки: по каждому виду шага — кусков за шаг и задач в куске, доля кусков главного, его время в своей доле
		 * и на барьере, задержка до первого куска рабочего и шаги без рабочих.
		 */
		public String line() {
			StringBuilder b = new StringBuilder("раздача пулу (за шаг):");
			boolean first = true;
			for (Kind k : KINDS) {
				if (steps(k) == 0) continue;
				b.append(first ? " " : "; ").append(k.ru).append(" — кусков ").append(f1(chunksPerStep(k))).append(" по ")
					.append(f1(chunk(k))).append(", главный взял ").append(Math.round(mainShare(k) * 100)).append("%, его доля ")
					.append(f2(mainMs(k))).append(" мс, барьер ").append(f2(waitMs(k))).append(" мс, первый рабочий через ")
					.append(wakeMs(k) < 0 ? "—" : f2(wakeMs(k)) + " мс");
				long alone = mainOnlySteps(k);
				if (alone > 0) b.append(", без рабочих ").append(alone).append(" из ").append(steps(k));
				first = false;
			}
			if (first) b.append(" шагов не было");
			return b.toString();
		}

		private static String f1(double d) {
			return String.format(Locale.forLanguageTag("ru"), "%.1f", d);
		}

		private static String f2(double d) {
			return String.format(Locale.forLanguageTag("ru"), "%.2f", d);
		}
	}
}
