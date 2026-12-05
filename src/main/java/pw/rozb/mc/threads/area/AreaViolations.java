package pw.rozb.mc.threads.area;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.debugreport.DebugReporter;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Нарушения замка 3×3 : поток области обратился к миру за пределами своего
 * замка. Режим {@code strict} (стенд) — исключение: фаза ломается, сервер останавливается с отчётом. Режим {@code soft}
 * (живой) — операция выполняется как есть, запись в счётчик и в лог без содержимого. Первые нарушения пишутся в лог со
 * стеком: по нему видно, какая механика вышла за замок.
 */
public final class AreaViolations {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int WITH_STACK = 20;
	private static final AtomicInteger LOGGED = new AtomicInteger();
	private static volatile boolean strict;

	private AreaViolations() {
	}

	public static void strict(boolean on) {
		strict = on;
	}

	/** Чанк вне замка 3×3 потока: {@code what} — что с ним делали. */
	public static void chunk(AreaPhase.Worker w, int chunkX, int chunkZ, String what) {
		String text = "поток области " + AreaGrid.text(w.area()) + ": " + what + " в чанке " + chunkX + "," + chunkZ
			+ " вне своего замка 3×3";
		ThreadsState.violations().recordLocal(text);
		IllegalStateException e = new IllegalStateException("rozb-threads, нарушение замка: " + text);
		// в отладочную отправку — без чанка: место только индексом области
		DebugReporter.areaViolation(what + " вне своего замка 3×3", w.area(), w.ticking, e);
		raise(text, e);
	}

	public static void report(String text) {
		ThreadsState.violations().recordLocal(text);
		IllegalStateException e = new IllegalStateException("rozb-threads, нарушение замка: " + text);
		DebugReporter.violation(text, 1, e);
		raise(text, e);
	}

	private static void raise(String text, IllegalStateException e) {
		if (LOGGED.getAndIncrement() < WITH_STACK) LOG.warn("Нарушение замка области: {}", text, e);
		if (strict) throw e;
	}
}
