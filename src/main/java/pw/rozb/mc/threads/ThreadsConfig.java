package pw.rozb.mc.threads;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Конфиг {@code config/rozb_threads/config.json}. Разбор и проверка значений — чистая Java без классов Minecraft.
 *
 * <p>Умолчания одни для всех серверов ({@link #defaults}): всё, что на замерах дало прирост, включено; что
 * прироста не дало или ещё не мерилось — выключено до замера. Нет файла — он создаётся с умолчаниями; нет поля в файле
 * — берётся умолчание, без предупреждения (в файле может быть только то, что владелец сервера меняет). Кривой файл или
 * недопустимое значение сервер не роняет: берётся умолчание, причина — в {@link Result#warnings()} (по-русски, без
 * содержимого файла: только имя поля и что сделано). Смена — перезапуск.
 *
 * <p>{@code trackerPool} — в режиме {@code compute} тик трекеров зоны и обход шага 0 фазы трекера идут в пуле
 * ({@code TrackerPhase}).
 *
 * <p>{@code spawnInEntities} (на замере хуже, выключен) — конвейер спавна: попытки идут в фазе сущностей, а не в фазе
 * чанков ({@code AreaChunks}).
 *
 * <p>{@code areaChunkCache} — кэш чанков потока области 32×32 вместо памятки на 4 записи и чтение чанка на входе
 * {@code Level.getChunk}, мимо обёртки C2ME ({@code AreaChunkMemo}, {@code AreaLevelChunkMixin}).
 *
 * <p>{@code fastLayouts} — раскладка чанков по областям пересобирается, только когда сменились записанные чанки
 * ({@code AreaLayout}), а проверка скорости сущностей перед раскладкой сущностей идёт в пуле ({@code AreaEntities}).
 *
 * <p>{@code spawnCapSkip} — чанк спавна получает только категории, которые ещё может пропустить лимит на игрока;
 * заведомо пустые проверки не идут ({@code AreaSpawnSkip}, только с VMP).
 *
 * <p>{@code areaOrderByTime} (не мерился, выключен) — области фазы сущностей раздаются пулу по времени, которое каждая
 * заняла на прошлом тике (с соседями по замку 3×3), а не по числу сущностей ({@code AreaOrder.byTime}).
 *
 * <p>{@code autosave} — плановое автосохранение чанков проходом со сроком: {@code spread} — выключатель, {@code spreadSeconds} — срок прохода.
 *
 * <p>{@code debugReport} (выключен: это не скорость, а отправка данных) — отладочный режим с отправкой пачек
 * на сервер разработчика; без годного {@code serverName} не включается. В файл с
 * умолчаниями не пишется.
 *
 * <p>Ключ {@code fixes.asyncLockOrder} (исправление Async, убрано) разбор пропускает молча; {@code dryRun}
 * читает {@code DryRunGate}.
 */
public record ThreadsConfig(
	Stages stages,
	int areaSizeChunks,
	int poolThreads,
	ViolationMode violationMode,
	int createStateCachePeriodTicks,
	List<String> mainThreadEntities,
	List<String> markedMods,
	TrackerMode trackerMode,
	boolean trackerPool,
	boolean spawnInEntities,
	boolean areaChunkCache,
	boolean fastLayouts,
	boolean spawnCapSkip,
	boolean areaOrderByTime,
	Fixes fixes,
	Autosave autosave,
	DebugReport debugReport
) {
	public static final int AREA_MIN = 1, AREA_MAX = 64;
	public static final int POOL_MIN = 1, POOL_MAX = 64;
	/** {@code poolThreads: 0} — размер пула по числу потоков процессора ({@link #autoPool}). */
	public static final int POOL_AUTO = 0;

	/**
	 * Пул по числу потоков процессора: три четверти, остальное — главному потоку, сборщику мусора и загрузке чанков.
	 * По замерам: на 6 потоках пул 4, на 8 пул 6 уже ничего не добавляет к пулу 4, на 16 пул 12 даёт
	 * столько же, сколько Async с его 12 потоками.
	 */
	public static int autoPool(int processors) {
		return Math.max(POOL_MIN, Math.min(POOL_MAX, processors * 3 / 4));
	}

	/** Размер пула, с которым мод работает: заданный или, при {@link #POOL_AUTO}, по числу потоков процессора. */
	public int effectivePoolThreads() {
		return poolThreads == POOL_AUTO ? autoPool(Runtime.getRuntime().availableProcessors()) : poolThreads;
	}
	public static final int PERIOD_MIN = 1, PERIOD_MAX = 200;

	/** Дешёвые правки этапа 0: два независимых флага. */
	public record Cheap(boolean createStateCache, boolean axiomPermCache) {
		public boolean any() {
			return createStateCache || axiomPermCache;
		}
	}

	/**
	 * Исправления чужих модов (не этапы): каждое — отдельный выключатель.
	 * {@code vmpGhostViewers} (по умолчанию включено) — при уходе игрока из мира снять его со всех трекеров сущностей (VMP
	 * снимает только со своих, и вышедший игрок остаётся в {@code seenBy}); ставится только при VMP. {@code vmpFarSync}
	 * (по умолчанию выключено, опытное) — сущность вне зоны симуляции, у которой есть зрители и чья
	 * позиция у клиентов отстала от серверной (телепорт, отбрасывание, последние шаги у границы зоны), получает
	 * {@code sendChanges} с {@code needsSync} — у VMP и в фазе трекера; ставится только при
	 * VMP.
	 */
	public record Fixes(boolean vmpGhostViewers, boolean vmpFarSync) {
		/** Всё выключено. */
		public static final Fixes NONE = new Fixes(false, false);
		public static final Fixes DEFAULT = new Fixes(true, false);
	}

	/**
	 * Плановое автосохранение со сроком: изменённые к автосохранению чанки пишутся не одним тиком, а
	 * равномерно за {@code spreadSeconds} секунд. Цена — этот срок добавляется к окну потери блоков при падении сервера.
	 * Остановка, {@code /save-all}, выгрузка чанка, сущности и POI — по ванили. Смена — перезапуск (миксины ставятся
	 * только при {@code spread: true}).
	 */
	public record Autosave(boolean spread, int spreadSeconds) {
		public static final int SECONDS_MIN = 1, SECONDS_MAX = 240, SECONDS_DEFAULT = 30;
		public static final Autosave OFF = new Autosave(false, SECONDS_DEFAULT);
		public static final Autosave DEFAULT = new Autosave(true, SECONDS_DEFAULT);
	}

	/**
	 * Отладочный режим: сводки тика и события пачкой раз в {@code periodSeconds}
	 * секунд на {@code endpoint}, при сбое — сразу. Ключа нет: сервер узнаём по имени {@code serverName}, которое
	 * вписывает владелец; без годного имени режим не включается ({@code enabled} тогда {@code false}).
	 * {@code includeProfile} — зарезервировано: профиль spark не собирается и не отправляется.
	 */
	public record DebugReport(boolean enabled, String serverName, String endpoint, int periodSeconds, boolean includeProfile) {
		public static final String ENDPOINT_DEFAULT = "https://threads.rozb.pw/api/report";
		public static final int PERIOD_MIN = 60, PERIOD_MAX = 3600, PERIOD_DEFAULT = 300;
		public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,40}");
		public static final DebugReport OFF = new DebugReport(false, "", ENDPOINT_DEFAULT, PERIOD_DEFAULT, false);
		private static final Set<String> FIELDS = Set.of("enabled", "serverName", "endpoint", "periodSeconds", "includeProfile");

		/**
		 * Годный адрес приёма: {@code https://} с хостом, без имени и пароля в адресе; {@code http://} — только на
		 * свой компьютер (127.0.0.1, localhost, [::1]) — для проверки.
		 */
		public static boolean endpointOk(String s) {
			if (s == null || s.isEmpty() || s.length() > 200) return false;
			try {
				java.net.URI u = new java.net.URI(s);
				String host = u.getHost();
				if (host == null || host.isEmpty() || u.getUserInfo() != null || u.getFragment() != null) return false;
				if ("https".equalsIgnoreCase(u.getScheme())) return true;
				return "http".equalsIgnoreCase(u.getScheme())
					&& (host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost") || host.equals("[::1]"));
			} catch (java.net.URISyntaxException e) {
				return false;
			}
		}
	}

	/** Выключатели этапов. */
	public record Stages(Cheap cheap, boolean tracker, boolean entities, boolean blocks) {
	}

	/** {@code soft} — нарушение считается и пишется в лог; {@code strict} — исключение (для тестов). */
	public enum ViolationMode {
		SOFT, STRICT;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * Режим этапа 1 (фаза трекера, выключатель {@code stages.tracker}). {@code compute} — параллельно только вычисление
	 * (кто кого должен видеть), изменение трекеров и отправка пакетов — на главном потоке в порядке VMP; {@code full} —
	 * три шага: трекер и его {@code ServerEntity} на каждом шаге принадлежат одному потоку,
	 * пакеты уходят из рабочих потоков; {@code sequential} — исходный путь VMP без пула, только замер фазы и проверка
	 * инвариантов (для сравнения на тестовом сервере).
	 */
	public enum TrackerMode {
		COMPUTE, FULL, SEQUENTIAL;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** Итог разбора: конфиг (всегда годный) и предупреждения о заменённом умолчанием. */
	public record Result(ThreadsConfig config, List<String> warnings) {
	}

	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	private static final Pattern ENTITY_ID = Pattern.compile("([a-z0-9_.-]+:)?[a-z0-9_./-]+");
	private static final Pattern MOD_ID = Pattern.compile("[a-z][a-z0-9_-]{1,63}");
	private static final int MAX_LIST = 1000;
	private static final Set<String> KNOWN = Set.of("stages", "areaSizeChunks", "poolThreads", "violationMode",
		"createStateCachePeriodTicks", "mainThreadEntities", "markedMods", "dryRun", "trackerMode", "trackerPool", "spawnInEntities", "areaChunkCache",
		"fastLayouts", "spawnCapSkip", "areaOrderByTime", "fixes", "autosave", "debugReport");

	/**
	 * Умолчания мода, одни для всех серверов — то, что проверено на рабочем сервере:
	 * кэши этапа 0, фаза трекера {@code compute} с пулом, сущности и чанки по областям (этап 2) с ускорениями
	 * {@code areaChunkCache}, {@code fastLayouts}, {@code spawnCapSkip}, исправление VMP {@code vmpGhostViewers},
	 * автосохранение со сроком 30 с; область 8 чанков, пул по числу потоков процессора, нарушения {@code soft}. Выключено
	 * то, что на замере хуже или ещё не мерилось: этап блоков, {@code spawnInEntities}, {@code areaOrderByTime},
	 * {@code vmpFarSync}; и отладочный режим. Части, конфликтующие с загруженными модами, снимают
	 * {@link ThreadsConflicts} и {@link AreaAsyncGuard}. Так мод работает и без файла, и с кривым файлом; от них же
	 * недостающие поля файла берут значения.
	 */
	public static ThreadsConfig defaults() {
		return new ThreadsConfig(new Stages(new Cheap(true, true), true, true, false),
			8, POOL_AUTO, ViolationMode.SOFT, 2, List.of(), List.of(), TrackerMode.COMPUTE,
			true, false, true, true, true, false, Fixes.DEFAULT, Autosave.DEFAULT, DebugReport.OFF);
	}

	/**
	 * Прочитать файл; нет файла — создать с {@link #defaults}. Ошибки ввода-вывода не роняют: файл не создался или не
	 * читается — {@link #defaults} (их же видит загрузчик миксинов, когда файла нет) и предупреждение.
	 */
	public static Result load(Path file) {
		if (!Files.exists(file)) {
			ThreadsConfig c = defaults();
			try {
				Files.createDirectories(file.getParent());
				Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
				Files.writeString(tmp, c.toJsonString(), StandardCharsets.UTF_8);
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (IOException | RuntimeException e) {
				return new Result(defaults(), List.of("не удалось создать " + file.getFileName() + " ("
					+ e.getClass().getSimpleName() + "), работаем без файла с умолчаниями"));
			}
			return new Result(c, List.of());
		}
		String text;
		try {
			text = Files.readString(file, StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			return new Result(defaults(), List.of("не удалось прочитать " + file.getFileName() + " ("
				+ e.getClass().getSimpleName() + "), взяты умолчания"));
		}
		// существующий файл не переписываем: даже кривой остаётся как есть, чтобы его можно было поправить руками
		return parse(text);
	}

	/** Разобрать текст файла; никогда не бросает. */
	public static Result parse(String text) {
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

		List<String> unknown = new ArrayList<>();
		for (String k : o.keySet()) if (!KNOWN.contains(k)) unknown.add(k.length() > 40 ? k.substring(0, 40) + "…" : k);
		if (!unknown.isEmpty()) {
			w.add("неизвестные поля пропущены: " + String.join(", ", unknown.subList(0, Math.min(5, unknown.size())))
				+ (unknown.size() > 5 ? " и ещё " + (unknown.size() - 5) : ""));
		}

		Stages stages = readStages(o, d.stages, w);
		int area = readInt(o, "areaSizeChunks", d.areaSizeChunks, AREA_MIN, AREA_MAX, w);
		int pool = readInt(o, "poolThreads", d.poolThreads, POOL_AUTO, POOL_MAX, w);
		int period = readInt(o, "createStateCachePeriodTicks", d.createStateCachePeriodTicks, PERIOD_MIN, PERIOD_MAX, w);
		ViolationMode mode = readMode(o, d.violationMode, w);
		List<String> entities = readIds(o, "mainThreadEntities", ENTITY_ID, true, w);
		List<String> mods = readIds(o, "markedMods", MOD_ID, false, w);
		TrackerMode tracker = readTrackerMode(o, d.trackerMode, w);
		boolean trackerPool = readBool(o, "", "trackerPool", d.trackerPool, w);
		boolean spawnInEntities = readBool(o, "", "spawnInEntities", d.spawnInEntities, w);
		boolean areaChunkCache = readBool(o, "", "areaChunkCache", d.areaChunkCache, w);
		boolean fastLayouts = readBool(o, "", "fastLayouts", d.fastLayouts, w);
		boolean spawnCapSkip = readBool(o, "", "spawnCapSkip", d.spawnCapSkip, w);
		boolean areaOrderByTime = readBool(o, "", "areaOrderByTime", d.areaOrderByTime, w);
		Fixes fixes = readFixes(o, d.fixes, w);
		Autosave autosave = readAutosave(o, d.autosave, w);
		DebugReport debug = readDebugReport(o, w);
		return new Result(new ThreadsConfig(stages, area, pool, mode, period, entities, mods, tracker, trackerPool, spawnInEntities,
			areaChunkCache, fastLayouts, spawnCapSkip, areaOrderByTime, fixes, autosave, debug), List.copyOf(w));
	}

	/**
	 * Нет поля или пустой объект — выключено, без предупреждений и без сети. Значения полей в предупреждения не попадают
	 * (имя сервера и адрес вписывает владелец).
	 */
	private static DebugReport readDebugReport(JsonObject o, List<String> w) {
		DebugReport def = DebugReport.OFF;
		if (!o.has("debugReport")) return def;
		if (!o.get("debugReport").isJsonObject()) {
			w.add("поле debugReport не объект, отладочный режим выключен");
			return def;
		}
		JsonObject r = o.getAsJsonObject("debugReport");
		List<String> unknown = new ArrayList<>();
		for (String k : r.keySet()) if (!DebugReport.FIELDS.contains(k)) unknown.add(k.length() > 40 ? k.substring(0, 40) + "…" : k);
		if (!unknown.isEmpty()) w.add("в debugReport неизвестные поля пропущены: " + String.join(", ", unknown.subList(0, Math.min(5, unknown.size()))));
		boolean enabled = r.has("enabled") && readBool(r, "debugReport", "enabled", false, w);
		String name = "";
		if (r.has("serverName")) {
			JsonElement e = r.get("serverName");
			String v = e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString().strip() : null;
			if (v != null && DebugReport.NAME.matcher(v).matches()) name = v;
			else if (v == null || !v.isEmpty()) w.add("поле debugReport.serverName негодное (латиница, цифры, «_», «.», «-», до 40 знаков)");
		}
		if (enabled && name.isEmpty()) {
			w.add("отладочный режим не включён: в debugReport.serverName нужно имя сервера (латиница, цифры, «_», «.», «-», до 40 знаков)");
			enabled = false;
		}
		String endpoint = def.endpoint();
		if (r.has("endpoint")) {
			JsonElement e = r.get("endpoint");
			String v = e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString().strip() : null;
			if (DebugReport.endpointOk(v)) endpoint = v;
			else w.add("поле debugReport.endpoint не адрес https://, взято " + DebugReport.ENDPOINT_DEFAULT);
		}
		int period = def.periodSeconds();
		if (r.has("periodSeconds")) {
			JsonElement e = r.get("periodSeconds");
			Integer v = null;
			if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
				try {
					v = new BigDecimal(e.getAsString()).intValueExact();
				} catch (NumberFormatException | ArithmeticException ignored) {
					// не целое или не влезает в int — ниже общее сообщение
				}
			}
			if (v == null) {
				w.add("поле debugReport.periodSeconds не целое число, взято " + period);
			} else if (v < DebugReport.PERIOD_MIN) {
				w.add("поле debugReport.periodSeconds меньше " + DebugReport.PERIOD_MIN + ", взято " + DebugReport.PERIOD_MIN);
				period = DebugReport.PERIOD_MIN;
			} else if (v > DebugReport.PERIOD_MAX) {
				w.add("поле debugReport.periodSeconds больше " + DebugReport.PERIOD_MAX + ", взято " + DebugReport.PERIOD_MAX);
				period = DebugReport.PERIOD_MAX;
			} else {
				period = v;
			}
		}
		boolean profile = r.has("includeProfile") && readBool(r, "debugReport", "includeProfile", false, w);
		return new DebugReport(enabled, name, endpoint, period, profile);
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
		return new Autosave(spread, seconds);
	}

	private static Fixes readFixes(JsonObject o, Fixes def, List<String> w) {
		if (!o.has("fixes")) return def;
		if (!o.get("fixes").isJsonObject()) {
			w.add("поле fixes не объект, исправления взяты по умолчанию");
			return def;
		}
		JsonObject f = o.getAsJsonObject("fixes");
		// asyncLockOrder (исправление Async, убрано) в старых файлах остаётся — пропускается молча, как и
		// любой другой ключ внутри fixes
		return new Fixes(readBool(f, "fixes", "vmpGhostViewers", def.vmpGhostViewers(), w),
			readBool(f, "fixes", "vmpFarSync", def.vmpFarSync(), w));
	}

	private static Stages readStages(JsonObject o, Stages def, List<String> w) {
		if (!o.has("stages")) return def;
		if (!o.get("stages").isJsonObject()) {
			w.add("поле stages не объект, этапы взяты по умолчанию");
			return def;
		}
		JsonObject s = o.getAsJsonObject("stages");
		Cheap cheap = def.cheap;
		if (s.has("cheap")) {
			if (s.get("cheap").isJsonObject()) {
				JsonObject c = s.getAsJsonObject("cheap");
				cheap = new Cheap(readBool(c, "stages.cheap", "createStateCache", def.cheap.createStateCache, w),
					readBool(c, "stages.cheap", "axiomPermCache", def.cheap.axiomPermCache, w));
			} else {
				w.add("поле stages.cheap не объект, взято по умолчанию");
			}
		}
		return new Stages(cheap, readBool(s, "stages", "tracker", def.tracker, w),
			readBool(s, "stages", "entities", def.entities, w), readBool(s, "stages", "blocks", def.blocks, w));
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
			for (TrackerMode m : TrackerMode.values()) if (m.id().equals(v)) return m;
		}
		w.add("поле trackerMode должно быть \"compute\", \"full\" или \"sequential\", взято " + def.id());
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

	public JsonObject toJson() {
		JsonObject cheap = new JsonObject();
		cheap.add("createStateCache", new JsonPrimitive(stages.cheap.createStateCache));
		cheap.add("axiomPermCache", new JsonPrimitive(stages.cheap.axiomPermCache));
		JsonObject st = new JsonObject();
		st.add("cheap", cheap);
		st.add("tracker", new JsonPrimitive(stages.tracker));
		st.add("entities", new JsonPrimitive(stages.entities));
		st.add("blocks", new JsonPrimitive(stages.blocks));
		JsonObject o = new JsonObject();
		o.add("stages", st);
		o.add("areaSizeChunks", new JsonPrimitive(areaSizeChunks));
		o.add("poolThreads", new JsonPrimitive(poolThreads));
		o.add("violationMode", new JsonPrimitive(violationMode.id()));
		o.add("createStateCachePeriodTicks", new JsonPrimitive(createStateCachePeriodTicks));
		o.add("mainThreadEntities", strings(mainThreadEntities));
		o.add("markedMods", strings(markedMods));
		o.add("trackerMode", new JsonPrimitive(trackerMode.id()));
		// все выключатели пишутся явно, и выключенные до замера (spawnInEntities, areaOrderByTime, fixes.vmpFarSync):
		// владелец сервера видит в файле всё, что можно переключить
		o.add("trackerPool", new JsonPrimitive(trackerPool));
		o.add("areaChunkCache", new JsonPrimitive(areaChunkCache));
		o.add("fastLayouts", new JsonPrimitive(fastLayouts));
		o.add("spawnCapSkip", new JsonPrimitive(spawnCapSkip));
		o.add("spawnInEntities", new JsonPrimitive(spawnInEntities));
		o.add("areaOrderByTime", new JsonPrimitive(areaOrderByTime));
		JsonObject fx = new JsonObject();
		fx.add("vmpGhostViewers", new JsonPrimitive(fixes.vmpGhostViewers()));
		fx.add("vmpFarSync", new JsonPrimitive(fixes.vmpFarSync()));
		o.add("fixes", fx);
		JsonObject as = new JsonObject();
		as.add("spread", new JsonPrimitive(autosave.spread()));
		as.add("spreadSeconds", new JsonPrimitive(autosave.spreadSeconds()));
		o.add("autosave", as);
		// отладочный режим в файл с умолчаниями не пишется; заданный переживает запись и чтение
		if (!debugReport.equals(DebugReport.OFF)) {
			JsonObject dr = new JsonObject();
			dr.add("enabled", new JsonPrimitive(debugReport.enabled()));
			dr.add("serverName", new JsonPrimitive(debugReport.serverName()));
			dr.add("endpoint", new JsonPrimitive(debugReport.endpoint()));
			dr.add("periodSeconds", new JsonPrimitive(debugReport.periodSeconds()));
			dr.add("includeProfile", new JsonPrimitive(debugReport.includeProfile()));
			o.add("debugReport", dr);
		}
		return o;
	}

	public String toJsonString() {
		return GSON.toJson(toJson()) + "\n";
	}

	private static JsonArray strings(List<String> l) {
		JsonArray a = new JsonArray();
		for (String s : l) a.add(s);
		return a;
	}
}
