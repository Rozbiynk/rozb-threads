package pw.rozb.mc.threads.tracker;

import pw.rozb.mc.threads.ThreadsConfig;

/**
 * Выключатель миксинов этапа 1: при {@code stages.tracker = false} ни один миксин фазы трекера не ставится — откат
 * этапа на живом равен «мода в трекере нет». Чистая Java.
 */
public final class TrackerGate {
	private static volatile String mixinProblem = "";

	private TrackerGate() {
	}

	/** Отметка загрузчика миксинов ({@code ThreadsMixinPlugin}): точка внедрения этапа 1 не на месте. */
	public static void mixinProblem(String what) {
		mixinProblem = mixinProblem.isEmpty() ? what : mixinProblem + "; " + what;
	}

	public static String mixinProblem() {
		return mixinProblem;
	}

	/** Ставить ли миксин фазы трекера с таким именем класса. */
	public static boolean apply(ThreadsConfig c, String mixinClassName) {
		return c.stages().tracker();
	}

	/** Ставить ли миксин фазы трекера с учётом наличия VMP. */
	public static boolean apply(ThreadsConfig c, String mixinClassName, boolean vmpLoaded) {
		return c.stages().tracker() && vmpLoaded;
	}
}
