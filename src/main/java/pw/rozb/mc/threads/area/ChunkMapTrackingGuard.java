package pw.rozb.mc.threads.area;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ограничитель отчётов и счётчик для перехвата прямых или внепотоковых обращений к {@code ChunkMap.addEntity} и
 * {@code ChunkMap.removeEntity} (чистая Java). Помогает выявить моды, трогающие трекер VMP мимо главного потока.
 */
public final class ChunkMapTrackingGuard {
	/** Как обработать вызов {@code ChunkMap.addEntity}/{@code removeEntity} в зависимости от текущего потока и состояния сервера. */
	public enum Route {
		PROCEED,
		DEFER_BARRIER,
		DEFER_MAIN,
		DROP_STOPPED
	}

	/** Сколько срабатываний одного вида логировать и отправлять в отладочный отчёт за запуск сервера. */
	static final int MAX_REPORTS = 8;

	private static final AtomicInteger WORKER_HITS = new AtomicInteger();
	private static final AtomicInteger FOREIGN_HITS = new AtomicInteger();

	private ChunkMapTrackingGuard() {
	}

	/** Определяет маршрут обработки вызова трекера. */
	public static Route route(boolean workerThread, boolean sameServerThread, boolean serverStopped) {
		if (workerThread) return Route.DEFER_BARRIER;
		if (sameServerThread) return Route.PROCEED;
		return serverStopped ? Route.DROP_STOPPED : Route.DEFER_MAIN;
	}

	/** Учитывает вызов из рабочего потока фазы областей ({@link AreaPhase.Worker}). */
	public static long nextWorkerHit() {
		return WORKER_HITS.incrementAndGet();
	}

	/** Учитывает внепотоковый вызов из стороннего фонового потока. */
	public static long nextForeignHit() {
		return FOREIGN_HITS.incrementAndGet();
	}

	/** Нужно ли писать лог и событие отчёта для данного порядкового срабатывания. */
	public static boolean shouldReport(long count) {
		return count > 0 && count <= MAX_REPORTS;
	}

	/** Сброс счётчиков (для тестов). */
	static void resetForTest() {
		WORKER_HITS.set(0);
		FOREIGN_HITS.set(0);
	}
}
