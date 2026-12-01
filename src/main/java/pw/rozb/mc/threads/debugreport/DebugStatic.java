package pw.rozb.mc.threads.debugreport;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Статическая часть пачки: версии, моды, конфиг, железо, флаги JVM, brand и MOTD сервера. Собирается при запуске
 * ({@link Base}), brand и MOTD — при запуске сервера и заново раз в промежуток сводки; static уходит с первой пачкой и
 * снова, когда изменился. Чистая Java: значения из загрузчика и сервера передаёт вызывающий.
 */
public final class DebugStatic {
	/** Флаг JVM с таким словом не отправляется целиком (там может быть пароль, ключ, токен). */
	private static final Pattern SECRET = Pattern.compile("(?i)pass|token|key|secret|auth|cred");
	private static final int MAX_ARGS = 100, MAX_ARG = 300, MAX_MODS = 1000;

	/** Мод: id и версия. */
	public record Mod(String id, String version) {
	}

	/**
	 * Неизменное за время работы: версии мода (с коммитом сборки), игры, загрузчика Fabric и Fabric API, моды верхнего
	 * уровня, конфиг {@code rozb_threads}, потоки процессора, предел кучи, флаги JVM.
	 */
	public record Base(String modVersion, String game, String fabricLoader, String fabricApi, List<Mod> mods,
			JsonObject config, int cpus, long heapMaxBytes, List<String> jvmArgs) {
	}

	private DebugStatic() {
	}

	/** Base с текущей JVM: потоки процессора, куча, флаги. */
	public static Base base(String modVersion, String game, String fabricLoader, String fabricApi, List<Mod> mods,
			JsonObject config) {
		List<String> args;
		try {
			args = java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments();
		} catch (RuntimeException | LinkageError e) {
			args = List.of();
		}
		return new Base(modVersion, game, fabricLoader, fabricApi, mods, config, Runtime.getRuntime().availableProcessors(),
			Runtime.getRuntime().maxMemory(), args);
	}

	/** Флаги JVM без похожих на секреты (весь флаг отбрасывается), каждый не длиннее предела. */
	public static List<String> jvmArgs(List<String> args) {
		List<String> out = new ArrayList<>();
		if (args == null) return out;
		for (String a : args) {
			if (a == null || SECRET.matcher(a).find()) continue;
			if (out.size() >= MAX_ARGS) break;
			out.add(DebugText.clip(a, MAX_ARG));
		}
		return out;
	}

	/** JSON static; brand и MOTD — как отдаёт сервер ({@code null} — ещё не запущен), каждое до 512 знаков. */
	public static JsonObject json(Base b, String brand, String motd) {
		JsonObject o = new JsonObject();
		o.addProperty("modVersion", b.modVersion());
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
		String br = DebugText.clip(brand == null ? "" : brand, DebugText.MAX_STATIC);
		String md = DebugText.clip(motd == null ? "" : motd, DebugText.MAX_STATIC);
		o.addProperty("brand", br);
		o.addProperty("motd", md);
		o.addProperty("motdPlain", DebugText.clip(DebugText.plain(motd), DebugText.MAX_STATIC));
		return o;
	}

	/** Моды из пар id → версия (для тестов и вызывающего). */
	public static List<Mod> mods(Map<String, String> byId) {
		List<Mod> out = new ArrayList<>();
		byId.forEach((id, v) -> out.add(new Mod(id, v)));
		return out;
	}
}
