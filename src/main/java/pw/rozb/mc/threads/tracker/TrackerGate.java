package pw.rozb.mc.threads.tracker;

import pw.rozb.mc.threads.ThreadsConfig;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Выключатель миксинов этапа 1: при {@code stages.tracker = false} ни один миксин фазы трекера не ставится — откат
 * этапа на живом равен «мода в трекере нет». Миксины режима {@code full} (подмена flush в {@code send}, замок на начало
 * и конец отслеживания) ставятся только в этом режиме и только со свойством JVM
 * {@code -Drozb.threads.tracker.allowFull=true}: {@code full} — режим стенда, на живой идёт {@code compute}. Конфиг
 * читается один раз при загрузке миксинов тем же разбором, что и у мода ({@link ThreadsConfig#parse}); нет файла или он
 * кривой — {@link ThreadsConfig#defaults} (как у самого мода). Чистая Java.
 */
public final class TrackerGate {
	public static final String ALLOW_FULL = "rozb.threads.tracker.allowFull";

	private static volatile ThreadsConfig config;
	private static volatile String mixinProblem = "";
	/** Загрузчик миксинов видел цели миксинов режима full на месте (метод и вызов {@code isSameThread}; методы пар). */
	private static volatile boolean flushMixinOk, pairingMixinOk;

	/** Режим, в котором фаза реально пойдёт, и почему он не тот, что в конфиге (пусто — тот же). */
	public record Mode(ThreadsConfig.TrackerMode mode, String note) {
	}

	private TrackerGate() {
	}

	/** Конфиг на момент загрузки миксинов (один раз; повторные вызовы возвращают первое значение). */
	public static ThreadsConfig load(Path configFile) {
		ThreadsConfig c = config;
		if (c == null) {
			c = read(configFile);
			config = c;
		}
		return c;
	}

	static ThreadsConfig read(Path configFile) {
		try {
			if (!Files.isRegularFile(configFile)) return ThreadsConfig.defaults();
			ThreadsConfig c = ThreadsConfig.parse(Files.readString(configFile)).config();
			if (c.debugReport().needsName()) {
				String saved = ThreadsConfig.readInstanceId(configFile);
				if (saved != null) c = ThreadsConfig.withDebugName(c, saved);
			}
			return c;
		} catch (Exception e) {
			return ThreadsConfig.defaults();
		}
	}

	/**
	 * Загрузчик миксинов снял с конфига части, конфликтующие с загруженными модами ({@code ThreadsConflicts}): дальше
	 * {@link #loaded} отдаёт этот конфиг — иначе мод счёл бы снятый этап «изменённым после загрузки миксинов».
	 */
	public static void conflictsApplied(ThreadsConfig c) {
		config = c;
	}

	/** Конфиг, по которому ставились миксины; null — загрузчик миксинов его не читал (миксины этапа не ставились). */
	public static ThreadsConfig loaded() {
		return config;
	}

	/** Отметка загрузчика миксинов ({@code ThreadsMixinPlugin}): точка внедрения этапа 1 не на месте. */
	public static void mixinProblem(String what) {
		mixinProblem = mixinProblem.isEmpty() ? what : mixinProblem + "; " + what;
	}

	public static String mixinProblem() {
		return mixinProblem;
	}

	public static void flushMixinOk(boolean ok) {
		flushMixinOk = ok;
	}

	public static void pairingMixinOk(boolean ok) {
		pairingMixinOk = ok;
	}

	public static boolean fullMixinsOk() {
		return flushMixinOk && pairingMixinOk;
	}

	public static boolean allowFullProperty() {
		return Boolean.getBoolean(ALLOW_FULL);
	}

	static boolean fullOnly(String mixinClassName) {
		return mixinClassName.endsWith(".TrackerFlushMixin") || mixinClassName.endsWith(".TrackerPairingMixin");
	}

	/** Ставить ли миксин фазы трекера с таким именем класса. */
	public static boolean apply(ThreadsConfig c, String mixinClassName) {
		return apply(c, mixinClassName, allowFullProperty());
	}

	static boolean apply(ThreadsConfig c, String mixinClassName, boolean allowFull) {
		if (!c.stages().tracker()) return false;
		return !fullOnly(mixinClassName) || c.trackerMode() == ThreadsConfig.TrackerMode.FULL && allowFull;
	}

	/**
	 * Режим, в котором фаза пойдёт: {@code full} только со свойством {@value #ALLOW_FULL}, при вставших миксинах flush и
	 * замка пар и при рабочем отражении polymer (иначе его «держатели» не уходят на главный поток) — иначе
	 * {@code compute} и причина.
	 */
	public static Mode resolve(ThreadsConfig.TrackerMode requested, boolean allowFull, boolean fullMixinsOk,
			boolean polymerOk) {
		if (requested != ThreadsConfig.TrackerMode.FULL) return new Mode(requested, "");
		if (!allowFull) {
			return new Mode(ThreadsConfig.TrackerMode.COMPUTE, "full только для стенда (нет -D" + ALLOW_FULL + "=true), идёт compute");
		}
		if (!fullMixinsOk) {
			return new Mode(ThreadsConfig.TrackerMode.COMPUTE, "миксины full (flush, замок пар) не встали, идёт compute");
		}
		if (!polymerOk) {
			return new Mode(ThreadsConfig.TrackerMode.COMPUTE, "отражение polymer не удалось, идёт compute");
		}
		return new Mode(requested, "");
	}
}
