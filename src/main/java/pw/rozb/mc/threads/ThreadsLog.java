package pw.rozb.mc.threads;

import org.slf4j.Logger;

/**
 * Подробные строки лога мода: при {@code verboseLogs} (или {@code -Drozb.threads.verboseLogs=true}) идут на {@code INFO},
 * иначе — на {@code DEBUG}. Чистая Java: ни одного класса Minecraft, вызывается и из загрузчика миксинов.
 */
public final class ThreadsLog {
	private static volatile boolean verbose = ThreadsProps.flag(ThreadsProps.VERBOSE_LOGS);

	private ThreadsLog() {}

	/** Задать подробный лог из конфига; свойство JVM {@code -Drozb.threads.verboseLogs=true} включает его и без конфига. */
	public static void configure(boolean cfgVerbose) {
		verbose = cfgVerbose || ThreadsProps.flag(ThreadsProps.VERBOSE_LOGS);
	}

	/** Подробный лог включён. */
	public static boolean verbose() {
		return verbose;
	}

	/** Писать подробную строку: при {@code verbose} — всегда, иначе — только когда {@code DEBUG} включён. */
	public static boolean detailEnabled(Logger log) {
		return verbose || log.isDebugEnabled();
	}

	/** Подробная строка: на {@code INFO} при {@code verbose}, иначе на {@code DEBUG}. */
	public static void detail(Logger log, String message) {
		if (verbose) log.info(message);
		else log.debug(message);
	}

	/** Подробная строка с одним аргументом: на {@code INFO} при {@code verbose}, иначе на {@code DEBUG}. */
	public static void detail(Logger log, String format, Object arg) {
		if (verbose) log.info(format, arg);
		else log.debug(format, arg);
	}

	/** Подробная строка с двумя аргументами: на {@code INFO} при {@code verbose}, иначе на {@code DEBUG}. */
	public static void detail(Logger log, String format, Object arg1, Object arg2) {
		if (verbose) log.info(format, arg1, arg2);
		else log.debug(format, arg1, arg2);
	}

	/** Подробная строка со списком аргументов: на {@code INFO} при {@code verbose}, иначе на {@code DEBUG}. */
	public static void detail(Logger log, String format, Object... args) {
		if (verbose) log.info(format, args);
		else log.debug(format, args);
	}
}