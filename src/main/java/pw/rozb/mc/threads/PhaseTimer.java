package pw.rozb.mc.threads;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Время фаз тика в скользящем окне в одну минуту: по имени фазы — число вызовов, сумма и максимум. Окно — 60
 * секундных вёдер на фазу, устаревшее ведро обнуляется при следующей записи в ту же ячейку. Потокобезопасен:
 * писать можно из любых потоков (замок короткий и свой у каждой фазы), читать — тоже.
 */
public final class PhaseTimer {
	public static final int WINDOW_SECONDS = 60;
	private static final long NANOS_PER_SECOND = 1_000_000_000L;

	/** Итог окна по фазе. Времена в наносекундах. */
	public record Stats(long count, long sumNanos, long maxNanos) {
		public double avgMs() {
			return count == 0 ? 0 : sumNanos / (double) count / 1e6;
		}

		public double maxMs() {
			return maxNanos / 1e6;
		}
	}

	private final LongSupplier clock;
	private final ConcurrentHashMap<String, Phase> phases = new ConcurrentHashMap<>();

	public PhaseTimer() {
		this(System::nanoTime);
	}

	/** Часы подставляются в тестах; значение — наносекунды с любого начала отсчёта, не убывающее. */
	PhaseTimer(LongSupplier nanoClock) {
		this.clock = nanoClock;
	}

	/** Текущее время часов таймера: замер — {@code t = now(); …; record(имя, now() - t)}. */
	public long now() {
		return clock.getAsLong();
	}

	/** Записать один вызов фазы длительностью {@code nanos} (отрицательное считается нулём). */
	public void record(String phase, long nanos) {
		if (phase == null || phase.isBlank()) throw new IllegalArgumentException("имя фазы пустое");
		long sec = Math.floorDiv(clock.getAsLong(), NANOS_PER_SECOND);
		phases.computeIfAbsent(phase, k -> new Phase()).add(sec, Math.max(0, nanos));
	}

	/** Итоги окна по всем фазам, у которых в последней минуте были вызовы; отсортировано по имени, неизменяемо. */
	public Map<String, Stats> snapshot() {
		long sec = Math.floorDiv(clock.getAsLong(), NANOS_PER_SECOND);
		Map<String, Stats> out = new TreeMap<>();
		phases.forEach((name, p) -> {
			Stats s = p.stats(sec);
			if (s.count() > 0) out.put(name, s);
		});
		return Collections.unmodifiableMap(out);
	}

	private static final class Phase {
		private final long[] second = new long[WINDOW_SECONDS];
		private final long[] count = new long[WINDOW_SECONDS];
		private final long[] sum = new long[WINDOW_SECONDS];
		private final long[] max = new long[WINDOW_SECONDS];

		Phase() {
			java.util.Arrays.fill(second, Long.MIN_VALUE);
		}

		synchronized void add(long sec, long nanos) {
			int i = (int) Math.floorMod(sec, (long) WINDOW_SECONDS);
			if (second[i] != sec) {
				second[i] = sec;
				count[i] = 0;
				sum[i] = 0;
				max[i] = 0;
			}
			count[i]++;
			sum[i] += nanos;
			if (nanos > max[i]) max[i] = nanos;
		}

		synchronized Stats stats(long nowSec) {
			long c = 0, s = 0, m = 0;
			for (int i = 0; i < WINDOW_SECONDS; i++) {
				if (second[i] > nowSec - WINDOW_SECONDS && second[i] <= nowSec) {
					c += count[i];
					s += sum[i];
					if (max[i] > m) m = max[i];
				}
			}
			return new Stats(c, s, m);
		}
	}
}
