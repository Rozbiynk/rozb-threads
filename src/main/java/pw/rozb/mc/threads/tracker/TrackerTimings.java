package pw.rozb.mc.threads.tracker;

import pw.rozb.mc.threads.PhaseTimer;

/** Замеры одной фазы мира. Объект переиспользуется между тиками. */
final class TrackerTimings {
	private final String phAll, phPar, phSeq, phWait, phMainWork, phCheck, phStaging, phStep0, phCollect, phMap, phReplay;
	/**
	 * Таймеры параллельного тика (в {@link PhaseTimer} — {@code трекер.*}). {@code трекер.staging} вложен в два других:
	 * выпуск из staging идёт внутри {@code трекер.шаг0}, циклы staging режима compute — внутри
	 * {@code трекер.проигрывание}; складывать staging с ними нельзя (так их и мерили в решении 52, значения сравнимы с
	 * прежними замерами). Таймер пишется только в тиках, где его часть шла: иначе нули занижали бы среднее.
	 */
	long parNanos, waitNanos, stagingNanos, step0Nanos, replayNanos;
	/** Время главного потока в своей доле шагов пула (без ожидания барьера) — {@code трекер.главный}. */
	long mainWorkNanos;
	/** Части шага 0 на главном потоке (путь с пулом): сбор номеров из карты VMP и обновление карты у сменивших чанк. */
	long collectNanos, mapNanos;
	/** В этом тике шаг 0 шёл с пулом (мерились {@link #collectNanos}, {@link #mapNanos}); шло проигрывание compute. */
	boolean step0Pooled, replayed;

	TrackerTimings(String dim) {
		phAll = "трекер " + dim;
		phPar = "трекер.параллельно " + dim;
		phSeq = "трекер.последовательно " + dim;
		phWait = "трекер.ожидание " + dim;
		phMainWork = "трекер.главный " + dim;
		phCheck = "трекер.проверка " + dim;
		phStaging = "трекер.staging " + dim;
		phStep0 = "трекер.шаг0 " + dim;
		phCollect = "трекер.шаг0.сбор " + dim;
		phMap = "трекер.шаг0.карта " + dim;
		phReplay = "трекер.проигрывание " + dim;
	}

	void reset() {
		parNanos = waitNanos = mainWorkNanos = stagingNanos = step0Nanos = replayNanos = collectNanos = mapNanos = 0;
		step0Pooled = replayed = false;
	}

	void checked(PhaseTimer timer, long elapsed) {
		timer.record(phCheck, elapsed);
	}

	void finish(PhaseTimer timer, long all, boolean parallel) {
		timer.record(phAll, all);
		pw.rozb.mc.threads.debugreport.DebugReporter.phase(pw.rozb.mc.threads.debugreport.TickStats.Phase.TRACKER, all);
		if (parallel) {
			timer.record(phPar, parNanos);
			timer.record(phWait, waitNanos);
			timer.record(phMainWork, mainWorkNanos);
			timer.record(phSeq, all - parNanos);
			timer.record(phStaging, stagingNanos);
			timer.record(phStep0, step0Nanos);
			if (step0Pooled) {
				timer.record(phCollect, collectNanos);
				timer.record(phMap, mapNanos);
			}
			if (replayed) timer.record(phReplay, replayNanos);
		}
	}
}
