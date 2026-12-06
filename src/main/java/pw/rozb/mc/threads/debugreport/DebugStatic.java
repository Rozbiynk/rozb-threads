package pw.rozb.mc.threads.debugreport;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Статическая часть пачки: версии, моды, конфиг, железо, флаги JVM, brand сервера. Собирается при запуске
 * ({@link Base}), brand — при запуске сервера и заново раз в промежуток сводки; static уходит с первой пачкой и
 * снова, когда изменился. Чистая Java: значения из загрузчика и сервера передаёт вызывающий.
 */
public final class DebugStatic {
	/** Флаг JVM с таким словом не отправляется целиком (там может быть пароль, ключ, токен). */
	private static final Pattern SECRET = Pattern.compile("(?i)pass|token|key|secret|auth|cred");
	/**
	 * Путь файловой системы во флаге JVM: абсолютный Unix ({@code /…}), Windows ({@code C:\…}, {@code C:/…}), UNC
	 * ({@code \\server\…}), домашний ({@code ~/…}, {@code ~user/…}) и адрес со схемой ({@code file:///…},
	 * {@code http://…}). Начинается только в начале флага или после разделителя ({@code = : , ;}, пробел, кавычка,
	 * {@code @}) — {@code a/b} внутри слова не путь; кончается на {@code , ; : = "} или {@code '}, так что форма флага
	 * остаётся: {@code -javaagent:<path>}, {@code -Xlog:gc*:file=<path>:time}, {@code -agentpath:<path>=port=1}.
	 */
	private static final Pattern PATH = Pattern.compile("(?<![^=:,;\\s\"'@])"
		+ "(?:[A-Za-z][A-Za-z0-9+.-]*://|~[A-Za-z0-9._-]*(?=/)|[A-Za-z]:(?=[\\\\/])|\\\\\\\\|(?=/))"
		+ "[^,;:=\"']*");
	private static final int MAX_ARGS = 100, MAX_ARG = 300, MAX_MODS = 1000;

	/** Мод: id и версия. */
	public record Mod(String id, String version) {
	}

	/**
	 * Неизменное за время работы: версии мода (с коммитом сборки), игры, загрузчика Fabric и Fabric API, моды верхнего
	 * уровня, конфиг {@code rozb_threads}, потоки процессора, предел кучи, флаги JVM; {@code statsOnly} — режим «только
	 * статистика» (мод в тик не вмешивается: сводки — замер «до»).
	 */
	public record Base(String modVersion, String game, String fabricLoader, String fabricApi, List<Mod> mods,
			JsonObject config, int cpus, long heapMaxBytes, List<String> jvmArgs, boolean statsOnly) {
		/** Без режима «только статистика». */
		public Base(String modVersion, String game, String fabricLoader, String fabricApi, List<Mod> mods,
				JsonObject config, int cpus, long heapMaxBytes, List<String> jvmArgs) {
			this(modVersion, game, fabricLoader, fabricApi, mods, config, cpus, heapMaxBytes, jvmArgs, false);
		}
	}

	private DebugStatic() {
	}

	/** Base с текущей JVM: потоки процессора, куча, флаги. */
	public static Base base(String modVersion, String game, String fabricLoader, String fabricApi, List<Mod> mods,
			JsonObject config, boolean statsOnly) {
		List<String> args;
		try {
			args = java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments();
		} catch (RuntimeException | LinkageError e) {
			args = List.of();
		}
		return new Base(modVersion, game, fabricLoader, fabricApi, mods, config, Runtime.getRuntime().availableProcessors(),
			Runtime.getRuntime().maxMemory(), args, statsOnly);
	}

	/**
	 * Флаги JVM без похожих на секреты (весь флаг отбрасывается), пути в них — {@code <path>} ({@link #noPaths}), каждый
	 * не длиннее предела.
	 */
	public static List<String> jvmArgs(List<String> args) {
		List<String> out = new ArrayList<>();
		if (args == null) return out;
		for (String a : args) {
			if (a == null || SECRET.matcher(a).find()) continue;
			if (out.size() >= MAX_ARGS) break;
			out.add(DebugText.clip(noPaths(a), MAX_ARG));
		}
		return out;
	}

	/**
	 * Флаг JVM, в котором каждый путь файловой системы целиком заменён на {@code <path>} (в путях бывают имя
	 * пользователя и раскладка дисков); остальной текст флага тот же, флаг без пути — как есть.
	 */
	public static String noPaths(String arg) {
		return PATH.matcher(arg).replaceAll("<path>");
	}

	/**
	 * JSON static; brand — как отдаёт сервер ({@code null} — ещё не запущен), до 512 знаков. MOTD нет : там
	 * бывают название и адрес сервера.
	 */
	public static JsonObject json(Base b, String brand) {
		return json(b, brand, null);
	}

	/**
	 * JSON static с фактическим состоянием этапов ({@code activeStages}: что реально включилось после загрузки миксинов
	 * и проверки VMP/конфликтов; {@code null} — ещё не известно или не передано).
	 */
	public static JsonObject json(Base b, String brand, Map<String, Boolean> activeStages) {
		JsonObject o = new JsonObject();
		o.addProperty("modVersion", b.modVersion());
		// признак режима: true — мод в тик не вмешивался (замер «до»), сводки этого запуска сравнивают с включённым модом
		o.addProperty("statsOnly", b.statsOnly());
		o.addProperty("game", b.game());
		o.addProperty("fabricLoader", b.fabricLoader());
		o.addProperty("fabricApi", b.fabricApi());
		o.addProperty("java", System.getProperty("java.version", "?") + " " + System.getProperty("java.vm.name", ""));
		o.addProperty("os", (System.getProperty("os.name", "?") + " " + System.getProperty("os.arch", "")).toLowerCase(Locale.ROOT).strip());
		o.addProperty("cpus", b.cpus());
		o.addProperty("heapMaxMb", b.heapMaxBytes() == Long.MAX_VALUE ? -1 : b.heapMaxBytes() >> 20);
		JsonArray args = new JsonArray();
		for (String a : jvmArgs(b.jvmArgs())) args.add(a);
		o.add("jvmArgs", args);
		JsonArray mods = new JsonArray();
		int n = 0;
		for (Mod m : b.mods()) {
			if (n++ >= MAX_MODS) break;
			JsonObject mo = new JsonObject();
			mo.addProperty("id", m.id());
			mo.addProperty("version", m.version());
			mods.add(mo);
		}
		o.add("mods", mods);
		o.add("config", b.config() == null ? new JsonObject() : b.config().deepCopy());
		if (activeStages != null && !activeStages.isEmpty()) {
			JsonObject act = new JsonObject();
			activeStages.forEach(act::addProperty);
			o.add("activeStages", act);
		}
		o.addProperty("brand", DebugText.clip(brand == null ? "" : brand, DebugText.MAX_STATIC));
		return o;
	}

	/** Моды из пар id → версия (для тестов и вызывающего). */
	public static List<Mod> mods(Map<String, String> byId) {
		List<Mod> out = new ArrayList<>();
		byId.forEach((id, v) -> out.add(new Mod(id, v)));
		return out;
	}
}
