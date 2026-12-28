package pw.rozb.mc.threads.tracker;

/**
 * Решение «параллельная фаза трекера против исходного {@code tick0} VMP» для одного мира ({@code TrackerPhase})
 * с гистерезисом 75%..100%. Чистая Java, без классов Minecraft.
 */
final class TrackerDispatchGate {
	private final int minPairs;
	private final int step0From;
	private final boolean poolStep0;
	private final int exitPairs;
	private final int exitTracked;
	private boolean parallel;

	TrackerDispatchGate(int minPairs, int step0From, boolean poolStep0) {
		this.minPairs = minPairs;
		this.step0From = step0From;
		this.poolStep0 = poolStep0;
		this.exitPairs = minPairs > 0 ? (minPairs * 3) / 4 : 0;
		this.exitTracked = step0From > 0 ? (step0From * 3) / 4 : 0;
	}

	boolean useParallel(int prevPairs, int totalTracked) {
		if (minPairs <= 0) {
			parallel = true;
			return true;
		}
		if (!parallel) {
			if (prevPairs >= minPairs || (poolStep0 && totalTracked >= step0From)) {
				parallel = true;
			}
		} else if (prevPairs < exitPairs && (!poolStep0 || totalTracked < exitTracked)) {
			parallel = false;
		}
		return parallel;
	}

	/**
	 * Стоит ли будить пул на подшаге {@code poolTickStep}. При {@code false} главный поток напрямую тикает трекеры
	 * в {@code replayPooled()} без {@code SendBuffer}.
	 */
	static boolean shouldPoolTick(int totalTickItems, int minPoolTick, int minPairs, boolean debugActive) {
		if (totalTickItems <= 0) return false;
		if (minPairs <= 0 || debugActive) return true;
		return totalTickItems >= minPoolTick;
	}
}
