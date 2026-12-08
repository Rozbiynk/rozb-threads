package pw.rozb.mc.threads;

import java.util.List;

/** Конфиги для тестов. Умолчания мода включают проверенное , а тестам сводки и выключателей нужно «всё выключено». */
public final class TestConfigs {
	private TestConfigs() {
	}

	/** Всё выключено: этапы, ускорения, исправления, автосохранение со сроком, отладочный режим. */
	public static ThreadsConfig allOff() {
		ThreadsConfig d = ThreadsConfig.defaults();
		return new ThreadsConfig(new ThreadsConfig.Stages(new ThreadsConfig.Cheap(false, false, false, false), false, false, false),
			d.areaSizeChunks(), d.poolThreads(), d.violationMode(), d.createStateCachePeriodTicks(), List.of(), List.of(),
			d.trackerMode(), false, false, false, false, false, ThreadsConfig.Fixes.NONE, ThreadsConfig.Autosave.OFF,
			ThreadsConfig.DebugReport.OFF);
	}
}
