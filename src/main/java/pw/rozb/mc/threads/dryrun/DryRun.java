package pw.rozb.mc.threads.dryrun;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Общая точка сухого прогона: записывающий ({@link #REC}), фоновый поток сжатия и расчёта, отметки точек, которые
 * заведомо не применились. Классов Minecraft не трогает — их держит {@link DryRunMc}.
 */
public final class DryRun {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final ExecutorService BACKGROUND = Executors.newSingleThreadExecutor(run -> {
		Thread t = new Thread(run, "rozb-threads-dryrun");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		return t;
	});
	public static final DryRunRecorder REC = new DryRunRecorder(System::nanoTime, BACKGROUND);
	private static final Set<DryRunPoint> NOT_APPLIED = EnumSet.noneOf(DryRunPoint.class);
	private static volatile DryRunSession last;

	static {
		REC.onCollected(DryRun::process);
	}

	private DryRun() {
	}

	/** Потоков на расчёт по тикам: немного, чтобы не мешать серверу (на хостинге 6 vCPU — 2). */
	static int parallelism() {
		return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 3));
	}

	/** Предел памяти под собранные данные: треть кучи, не больше 1 ГиБ. */
	public static long byteBudget() {
		return Math.min(1L << 30, Runtime.getRuntime().maxMemory() / 3);
	}

	/** Запустить; null — принято, иначе причина отказа. */
	public static String start(String label, int ticks, Map<String, String> meta, Path outDir) {
		DryRunSession s = new DryRunSession(label, ticks, byteBudget(), meta, outDir,
			DryRunGate.syncLoads() ? new SyncLoadStats() : null);
		String err = REC.start(s);
		if (err == null) last = s;
		return err;
	}

	public static String stop() {
		return REC.stop();
	}

	/** Последний сеанс (идущий или законченный); null — не запускался. */
	public static DryRunSession last() {
		return last;
	}

	/** Загрузчик миксинов увидел, что цели точки нет (метод переписан или переименован другим модом). */
	public static synchronized void notApplied(DryRunPoint p) {
		NOT_APPLIED.add(p);
	}

	public static synchronized List<DryRunPoint> notApplied() {
		return List.copyOf(NOT_APPLIED);
	}

	/** Расчёт и файлы (фоновый поток, после сжатия последнего тика). */
	private static void process(DryRunSession s) {
		long t = System.nanoTime();
		try {
			s.worldNames(REC.worldNames());
			double ns = DryRunAnalysis.calibrate();
			DryRunAnalysis.Result r = DryRunAnalysis.run(s, s.worldNames(), parallelism(), ns);
			List<Path> files = DryRunReport.write(s, r).stream().map(p -> p.toAbsolutePath().normalize()).toList();
			s.done(r, files);
			LOG.info("Сухой прогон «{}»: тиков {}, расчёт {} с, итог — {}", s.label(), r.ticks(),
				(System.nanoTime() - t) / 1_000_000_000L, files.get(0));
			for (String line : DryRunReport.summary(r, DryRunReport.async(s))) LOG.info("Сухой прогон: {}", line.strip());
			if (s.syncLoads() != null) LOG.info("Сухой прогон: {}", SyncLoadReport.line(s.syncLoads().result()).strip());
		} catch (Exception | OutOfMemoryError | StackOverflowError e) {
			s.failed(e.toString());
			LOG.warn("Сухой прогон «{}»: расчёт не удался", s.label(), e);
		}
	}
}
