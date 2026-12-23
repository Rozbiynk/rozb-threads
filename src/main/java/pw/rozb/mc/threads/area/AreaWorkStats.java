package pw.rozb.mc.threads.area;

/** Накопленные замеры фазы на главном потоке. Пустые миры не входят в среднее по запускам. */
final class AreaWorkStats {
	long areas, parallel, safepoints, nanos, peakNanos, runs, workerNanos, longestNanos;

	void record(AreaPhase.Result result) {
		areas += result.areas();
		parallel += result.maxParallel();
		safepoints += result.safepoints();
		nanos += result.nanos();
		peakNanos = Math.max(peakNanos, result.nanos());
		runs++;
		workerNanos += result.workNanos();
		longestNanos += result.maxAreaNanos();
	}

	String perRun(long total) {
		return String.format("%.2f", total / 1e6 / Math.max(1, runs));
	}

	void reset() {
		areas = parallel = safepoints = nanos = peakNanos = runs = workerNanos = longestNanos = 0;
	}
}
