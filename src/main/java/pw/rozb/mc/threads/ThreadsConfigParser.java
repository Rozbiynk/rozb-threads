package pw.rozb.mc.threads;

import static pw.rozb.mc.threads.ThreadsConfig.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Разбор JSON без обращения к диску и без создания идентификатора сервера. */
final class ThreadsConfigParser {
	private ThreadsConfigParser() {}

	private static final Pattern ENTITY_ID = Pattern.compile("([a-z0-9_.-]+:)?[a-z0-9_./-]+");
	private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
	private static final int MAX_LIST = 1000;
	// spawnInEntities (конвейер спавна, убран по ) в старых файлах остаётся — знаком, чтобы не было
	// предупреждения, но не читается
	private static final Set<String> KNOWN = Set.of("stages", "areaSizeChunks", "poolThreads", "violationMode",
		"createStateCachePeriodTicks", "mainThreadEntities", "markedMods", "dryRun", "trackerMode", "trackerPool", "spawnInEntities", "areaChunkCache",
		"fastLayouts", "spawnCapSkip", "globalMobCap", "areaOrderByTime", "verboseLogs", "fixes", "autosave", "debugReport",
		STATS_ONLY);

	/** Разобрать текст файла; никогда не бросает. */
	static Result parse(String text) {
		List<String> w = new ArrayList<>();
		JsonElement root;
		try {
			root = JsonParser.parseString(text == null ? "" : text);
		} catch (RuntimeException e) {
			w.add("ошибка синтаксиса JSON, весь конфиг взят по умолчанию");
			return new Result(defaults(), w);
		}
		if (!root.isJsonObject()) {
			w.add("корень конфига не объект JSON, весь конфиг взят по умолчанию");
			return new Result(defaults(), w);
		}
		JsonObject o = root.getAsJsonObject();
		ThreadsConfig d = defaults();
		boolean statsOnly = readBool(o, "", STATS_ONLY, false, w);

		List<String> unknown = new ArrayList<>();
		for (String k : o.keySet()) if (!KNOWN.contains(k)) unknown.add(k.length() > 40 ? k.substring(0, 40) + "…" : k);
		if (!unknown.isEmpty()) {
			w.add("неизвестные поля пропущены: " + String.join(", ", unknown.subList(0, Math.min(5, unknown.size())))
				+ (unknown.size() > 5 ? " и ещё " + (unknown.size() - 5) : ""));
		}

		Stages stages = readStages(o, d.stages(), w);
		int area = readInt(o, "areaSizeChunks", d.areaSizeChunks(), AREA_MIN, AREA_MAX, w);
		int pool = readInt(o, "poolThreads", d.poolThreads(), POOL_AUTO, POOL_MAX, w);
		int period = readInt(o, "createStateCachePeriodTicks", d.createStateCachePeriodTicks(), PERIOD_MIN, PERIOD_MAX, w);
		ViolationMode mode = readMode(o, d.violationMode(), w);
		List<String> entities = readIds(o, "mainThreadEntities", ENTITY_ID, true, w);
		List<String> mods = readIds(o, "markedMods", MOD_ID, false, w);
		TrackerMode tracker = readTrackerMode(o, d.trackerMode(), w);
		boolean trackerPool = readBool(o, "", "trackerPool", d.trackerPool(), w);
		boolean areaChunkCache = readBool(o, "", "areaChunkCache", d.areaChunkCache(), w);
		boolean fastLayouts = readBool(o, "", "fastLayouts", d.fastLayouts(), w);
		boolean spawnCapSkip = readBool(o, "", "spawnCapSkip", d.spawnCapSkip(), w);
		boolean globalMobCap = readBool(o, "", "globalMobCap", d.globalMobCap(), w);
		boolean areaOrderByTime = readBool(o, "", "areaOrderByTime", d.areaOrderByTime(), w);
		boolean verboseLogs = readBool(o, "", "verboseLogs", d.verboseLogs(), w);
		Fixes fixes = readFixes(o, d.fixes(), w);
		Autosave autosave = readAutosave(o, d.autosave(), w);
		DebugReport debug = readDebugReport(o, w);
		// остальные ключи разобраны (предупреждения о них — к моменту, когда ключ снимут), но не действуют
		if (statsOnly) return new Result(statsOnlyConfig(debug, verboseLogs), List.copyOf(w));
		return new Result(new ThreadsConfig(stages, area, pool, mode, period, entities, mods, tracker, trackerPool,
			areaChunkCache, fastLayouts, spawnCapSkip, globalMobCap, areaOrderByTime, fixes, autosave, debug, false, verboseLogs),
			List.copyOf(w));
	}

	/**
	 * Нет поля или пустой объект — отправка выключена ({@link DebugReport#DEFAULT}), без
	 * предупреждений. Явный {@code "enabled": false} — выключено. Кривое там, где владелец явно что-то вписал (раздел не
	 * объект, {@code enabled} не true/false, негодное имя), — выключено с предупреждением: лучше не отправлять, чем
	 * отправлять против воли. Значения полей в предупреждения не попадают (имя сервера и адрес вписывает владелец).
	 */
	private static DebugReport readDebugReport(JsonObject o, List<String> w) {
		DebugReport def = DebugReport.DEFAULT;
		if (!o.has("debugReport")) return def;
		if (!o.get("debugReport").isJsonObject()) {
			w.add("поле debugReport не объект, отладочная отправка выключена");
			return DebugReport.OFF;
		}
		JsonObject r = o.getAsJsonObject("debugReport");
		List<String> unknown = new ArrayList<>();
		for (String k : r.keySet()) if (!DebugReport.FIELDS.contains(k)) unknown.add(k.length() > 40 ? k.substring(0, 40) + "…" : k);
		if (!unknown.isEmpty()) w.add("в debugReport неизвестные поля пропущены: " + String.join(", ", unknown.subList(0, Math.min(5, unknown.size()))));
		boolean enabled = def.enabled();
		if (r.has("enabled")) {
			JsonElement e = r.get("enabled");
			if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) {
				enabled = e.getAsBoolean();
			} else {
				w.add("поле debugReport.enabled не true/false, отладочная отправка выключена");
				enabled = false;
			}
		}
		String name = "";
		if (r.has("serverName")) {
			JsonElement e = r.get("serverName");
			// null и пустая строка — как нет поля: имя создаст load
			String v = e.isJsonNull() ? ""
				: e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString().strip() : null;
			if (v != null && (v.isEmpty() || DebugReport.NAME.matcher(v).matches())) {
				name = v;
			} else {
				w.add("поле debugReport.serverName негодное (латиница, цифры, «_», «.», «-», до 40 знаков)"
					+ (enabled ? ", отладочная отправка выключена" : ""));
				enabled = false;
			}
		}
		String endpoint = def.endpoint();
		if (r.has("endpoint")) {
			JsonElement e = r.get("endpoint");
			String v = e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString().strip() : null;
			if (DebugReport.endpointOk(v)) endpoint = v;
			else w.add("поле debugReport.endpoint не адрес https://, взято " + DebugReport.ENDPOINT_DEFAULT);
		}
		int period = readClampedInt(r, "periodSeconds", def.periodSeconds(), DebugReport.PERIOD_MIN,
			DebugReport.PERIOD_MAX, w);
		boolean profile = r.has("includeProfile") && readBool(r, "debugReport", "includeProfile", false, w);
		int spoolMb = readClampedInt(r, "spoolMaxMegabytes", def.spoolMaxMegabytes(), DebugReport.SPOOL_MB_MIN,
			DebugReport.SPOOL_MB_MAX, w);
		int spoolDays = readClampedInt(r, "spoolMaxDays", def.spoolMaxDays(), DebugReport.SPOOL_DAYS_MIN,
			DebugReport.SPOOL_DAYS_MAX, w);
		int slowTick = readClampedInt(r, "slowTickMillis", def.slowTickMillis(), DebugReport.SLOW_MS_MIN,
			DebugReport.SLOW_MS_MAX, w);
		int slowAutosave = readClampedInt(r, "slowAutosaveMillis", def.slowAutosaveMillis(), DebugReport.SLOW_MS_MIN,
			DebugReport.SLOW_MS_MAX, w);
		return new DebugReport(enabled, name, endpoint, period, profile, spoolMb, spoolDays, slowTick, slowAutosave);
	}

	/**
	 * Целое число из {@code debugReport} по образцу {@code periodSeconds}: не целое или не число — умолчание; меньше
	 * минимума или больше максимума — граница. Поле не задано — умолчание без предупреждения; в текстах предупреждений
	 * значения из файла не подставляются, только границы и умолчание.
	 */
	private static int readClampedInt(JsonObject r, String field, int def, int min, int max, List<String> w) {
		if (!r.has(field)) return def;
		JsonElement e = r.get(field);
		Integer v = null;
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
			try {
				v = new BigDecimal(e.getAsString()).intValueExact();
			} catch (NumberFormatException | ArithmeticException ignored) {
				// не целое или не влезает в int — ниже общее сообщение
			}
		}
		if (v == null) {
			w.add("поле debugReport." + field + " не целое число, взято " + def);
			return def;
		}
		if (v < min) {
			w.add("поле debugReport." + field + " меньше " + min + ", взято " + min);
			return min;
		}
		if (v > max) {
			w.add("поле debugReport." + field + " больше " + max + ", взято " + max);
			return max;
		}
		return v;
	}

	private static Autosave readAutosave(JsonObject o, Autosave def, List<String> w) {
		if (!o.has("autosave")) return def;
		if (!o.get("autosave").isJsonObject()) {
			w.add("поле autosave не объект, взято по умолчанию (spread " + def.spread() + ", spreadSeconds "
				+ def.spreadSeconds() + ")");
			return def;
		}
		JsonObject a = o.getAsJsonObject("autosave");
		boolean spread = readBool(a, "autosave", "spread", def.spread(), w);
		int seconds = readInt(a, "autosave.", "spreadSeconds", def.spreadSeconds(), Autosave.SECONDS_MIN, Autosave.SECONDS_MAX, w);
		boolean spreadEntities = readBool(a, "autosave", "spreadEntities", def.spreadEntities(), w);
		boolean spreadPlayers = readBool(a, "autosave", "spreadPlayers", def.spreadPlayers(), w);
		boolean asyncFiles = readBool(a, "autosave", "asyncFiles", def.asyncFiles(), w);
		return new Autosave(spread, seconds, spreadEntities, spreadPlayers, asyncFiles);
	}

	private static Fixes readFixes(JsonObject o, Fixes def, List<String> w) {
		if (!o.has("fixes")) return def;
		if (!o.get("fixes").isJsonObject()) {
			w.add("поле fixes не объект, исправления взяты по умолчанию");
			return def;
		}
		JsonObject f = o.getAsJsonObject("fixes");
		// asyncLockOrder (исправление Async, убрано по ) в старых файлах остаётся — пропускается молча, как и
		// любой другой ключ внутри fixes
		return new Fixes(readBool(f, "fixes", "vmpGhostViewers", def.vmpGhostViewers(), w),
			readBool(f, "fixes", "vmpFarSync", def.vmpFarSync(), w),
			readBool(f, "fixes", "vmpTicketLevels", def.vmpTicketLevels(), w));
	}

	private static Stages readStages(JsonObject o, Stages def, List<String> w) {
		if (!o.has("stages")) return def;
		if (!o.get("stages").isJsonObject()) {
			w.add("поле stages не объект, этапы взяты по умолчанию");
			return def;
		}
		JsonObject s = o.getAsJsonObject("stages");
		Cheap cheap = def.cheap();
		if (s.has("cheap")) {
			if (s.get("cheap").isJsonObject()) {
				JsonObject c = s.getAsJsonObject("cheap");
				cheap = new Cheap(readBool(c, "stages.cheap", "createStateCache", def.cheap().createStateCache(), w),
					readBool(c, "stages.cheap", "axiomPermCache", def.cheap().axiomPermCache(), w),
					readBool(c, "stages.cheap", "invRestoreCache", def.cheap().invRestoreCache(), w),
					readBool(c, "stages.cheap", "ledgerFastLog", def.cheap().ledgerFastLog(), w));
			} else {
				w.add("поле stages.cheap не объект, взято по умолчанию");
			}
		}
		return new Stages(cheap, readBool(s, "stages", "tracker", def.tracker(), w),
			readBool(s, "stages", "entities", def.entities(), w), readBool(s, "stages", "blocks", def.blocks(), w));
	}

	/** Нет поля — умолчание без предупреждения; не true/false — умолчание с предупреждением. */
	private static boolean readBool(JsonObject o, String path, String name, boolean def, List<String> w) {
		String full = path.isEmpty() ? name : path + "." + name;
		if (!o.has(name)) return def;
		JsonElement e = o.get(name);
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) return e.getAsBoolean();
		w.add("поле " + full + " не true/false, взято " + def);
		return def;
	}

	private static int readInt(JsonObject o, String name, int def, int min, int max, List<String> w) {
		return readInt(o, "", name, def, min, max, w);
	}

	/** {@code prefix} — путь вложенного поля для предупреждения ({@code "autosave."}), у полей корня пустой. */
	private static int readInt(JsonObject o, String prefix, String name, int def, int min, int max, List<String> w) {
		if (!o.has(name)) return def;
		JsonElement e = o.get(name);
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
			try {
				int v = new BigDecimal(e.getAsString()).intValueExact();
				if (v >= min && v <= max) return v;
				w.add("поле " + prefix + name + " вне диапазона " + min + ".." + max + ", взято " + def);
				return def;
			} catch (NumberFormatException | ArithmeticException ignored) {
				// не целое или не влезает в int — ниже общее сообщение
			}
		}
		w.add("поле " + prefix + name + " не целое число " + min + ".." + max + ", взято " + def);
		return def;
	}

	private static ViolationMode readMode(JsonObject o, ViolationMode def, List<String> w) {
		if (!o.has("violationMode")) return def;
		JsonElement e = o.get("violationMode");
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
			String v = e.getAsString().strip().toLowerCase(Locale.ROOT);
			for (ViolationMode m : ViolationMode.values()) if (m.id().equals(v)) return m;
		}
		w.add("поле violationMode должно быть \"soft\" или \"strict\", взято " + def.id());
		return def;
	}

	private static TrackerMode readTrackerMode(JsonObject o, TrackerMode def, List<String> w) {
		if (!o.has("trackerMode")) return def;
		JsonElement e = o.get("trackerMode");
		if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
			String v = e.getAsString().strip().toLowerCase(Locale.ROOT);
			if ("full".equals(v)) {
				w.add("режим trackerMode \"full\" удалён, взято " + TrackerMode.COMPUTE.id());
				return TrackerMode.COMPUTE;
			}
			for (TrackerMode m : TrackerMode.values()) if (m.id().equals(v)) return m;
		}
		w.add("поле trackerMode должно быть \"compute\" или \"sequential\", взято " + def.id());
		return def;
	}

	/**
	 * Список строк по образцу; негодные элементы пропускаются, повторы убираются. Для id сущностей без пространства имён
	 * добавляется minecraft:. Нет поля — пустой список (умолчание обоих списков), без предупреждения.
	 */
	private static List<String> readIds(JsonObject o, String name, Pattern pattern, boolean entityIds, List<String> w) {
		if (!o.has(name)) return List.of();
		JsonElement e = o.get(name);
		if (!e.isJsonArray()) {
			w.add("поле " + name + " не массив, список пустой");
			return List.of();
		}
		JsonArray a = e.getAsJsonArray();
		Set<String> out = new LinkedHashSet<>();
		int bad = 0;
		for (int i = 0; i < a.size(); i++) {
			JsonElement x = a.get(i);
			String v = x.isJsonPrimitive() && x.getAsJsonPrimitive().isString() ? x.getAsString().strip() : null;
			if (v == null || v.length() > 128 || !pattern.matcher(v).matches() || out.size() >= MAX_LIST) {
				bad++;
				continue;
			}
			out.add(entityIds && v.indexOf(':') < 0 ? "minecraft:" + v : v);
		}
		if (bad > 0) w.add("в поле " + name + " пропущено негодных элементов: " + bad);
		return List.copyOf(out);
	}
}
