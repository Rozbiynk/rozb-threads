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
 * <p>{@code debugReport} (включён по умолчанию; отказ — {@code "enabled": false}) — отладочный режим с
 * отправкой пачек на сервер разработчика. Нет {@code serverName} — {@link #load} создаёт
 * анонимное имя {@code auto-} и 8 случайных шестнадцатеричных знаков и дописывает его в файл.
 *
 * <p>{@code statsOnly} (по умолчанию {@code false}) — режим «только статистика»: мод в тик не вмешивается, все
 * остальные ключи файла, кроме {@code debugReport}, не действуют ({@link #statsOnlyConfig}). Нужен, чтобы
 * собрать на сервере замер «до» тем же отправщиком: ставят мод с ключом (отправка включена по умолчанию), через
 * неделю ключ снимают. Его видят и загрузчик миксинов (тот же разбор — ни одного миксина), и {@code DryRunGate}.
 *
 * <p>Ключи {@code fixes.asyncLockOrder} (исправление Async, убрано) и {@code spawnInEntities} (конвейер
 * спавна, убран) разбор пропускает молча; {@code dryRun} читает {@code DryRunGate}.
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
	boolean areaChunkCache,
	boolean fastLayouts,
	boolean spawnCapSkip,
	boolean areaOrderByTime,
	Fixes fixes,
	Autosave autosave,
	DebugReport debugReport,
	boolean statsOnly
) {
	/** Ключ режима «только статистика» ({@link #statsOnlyConfig}). */
	public static final String STATS_ONLY = "statsOnly";

	/** Конфиг без режима «только статистика» — как до появления ключа. */
	public ThreadsConfig(Stages stages, int areaSizeChunks, int poolThreads, ViolationMode violationMode,
			int createStateCachePeriodTicks, List<String> mainThreadEntities, List<String> markedMods, TrackerMode trackerMode,
			boolean trackerPool, boolean areaChunkCache, boolean fastLayouts, boolean spawnCapSkip,
			boolean areaOrderByTime, Fixes fixes, Autosave autosave, DebugReport debugReport) {
		this(stages, areaSizeChunks, poolThreads, violationMode, createStateCachePeriodTicks, mainThreadEntities, markedMods,
			trackerMode, trackerPool, areaChunkCache, fastLayouts, spawnCapSkip, areaOrderByTime, fixes, autosave,
			debugReport, false);
	}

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
	 * секунд на {@code endpoint}, при сбое — сразу. Включён по умолчанию, выключает {@code "enabled": false}.
	 * Ключа нет: сервер узнаём по имени {@code serverName}; нет имени — {@link ThreadsConfig#load} создаёт анонимное
	 * {@code auto-xxxxxxxx} ({@link #needsName}). Негодное имя, вписанное владельцем, выключает отправку.
	 * {@code includeProfile} — зарезервировано: профиль spark не собирается и не отправляется.
	 */
	public record DebugReport(boolean enabled, String serverName, String endpoint, int periodSeconds, boolean includeProfile) {
		public static final String ENDPOINT_DEFAULT = "https://threads.rozb.pw/api/report";
		public static final int PERIOD_MIN = 60, PERIOD_MAX = 3600, PERIOD_DEFAULT = 300;
		public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,40}");
		/** Анонимное имя, которое создаёт мод: {@code auto-} и 8 случайных шестнадцатеричных знаков. */
		public static final Pattern AUTO_NAME = Pattern.compile("auto-[0-9a-f]{8}");
		/** Выключено ({@code "enabled": false}): ни потока, ни сети. */
		public static final DebugReport OFF = new DebugReport(false, "", ENDPOINT_DEFAULT, PERIOD_DEFAULT, false);
		/** Умолчание: включено, имени ещё нет — его создаёт {@link ThreadsConfig#load}. */
		public static final DebugReport DEFAULT = new DebugReport(true, "", ENDPOINT_DEFAULT, PERIOD_DEFAULT, false);
		private static final Set<String> FIELDS = Set.of("enabled", "serverName", "endpoint", "periodSeconds", "includeProfile");

		/** Включено, но имени нет: до отправки нужно анонимное имя ({@link ThreadsConfig#load}). */
		public boolean needsName() {
			return enabled && serverName.isEmpty();
		}

		/** Отправка идёт: включено и есть имя. */
		public boolean active() {
			return enabled && !serverName.isEmpty();
		}

		public DebugReport withName(String name) {
			return new DebugReport(enabled, name, endpoint, periodSeconds, includeProfile);
		}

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
	// spawnInEntities (конвейер спавна, убран) в старых файлах остаётся — знаком, чтобы не было
	// предупреждения, но не читается
	private static final Set<String> KNOWN = Set.of("stages", "areaSizeChunks", "poolThreads", "violationMode",
		"createStateCachePeriodTicks", "mainThreadEntities", "markedMods", "dryRun", "trackerMode", "trackerPool", "spawnInEntities", "areaChunkCache",
		"fastLayouts", "spawnCapSkip", "areaOrderByTime", "fixes", "autosave", "debugReport", STATS_ONLY);

	/**
	 * Умолчания мода, одни для всех серверов — то, что проверено на рабочем сервере:
	 * кэши этапа 0, фаза трекера {@code compute} с пулом, сущности и чанки по областям (этап 2) с ускорениями
	 * {@code areaChunkCache}, {@code fastLayouts}, {@code spawnCapSkip}, исправление VMP {@code vmpGhostViewers},
	 * автосохранение со сроком 30 с; область 8 чанков, пул по числу потоков процессора, нарушения {@code soft}. Выключено
	 * то, что на замере хуже или ещё не мерилось: этап блоков, {@code areaOrderByTime},
	 * {@code vmpFarSync}. Отладочная отправка включена по умолчанию, имя сервера к ней добавляет {@link #load}. Части, конфликтующие с загруженными модами, снимают
	 * {@link ThreadsConflicts} и {@link AreaAsyncGuard}. Так мод работает и без файла, и с кривым файлом; от них же
	 * недостающие поля файла берут значения.
	 */
	public static ThreadsConfig defaults() {
		return new ThreadsConfig(new Stages(new Cheap(true, true), true, true, false),
			8, POOL_AUTO, ViolationMode.SOFT, 2, List.of(), List.of(), TrackerMode.COMPUTE,
			true, true, true, true, false, Fixes.DEFAULT, Autosave.DEFAULT, DebugReport.DEFAULT);
	}

	/**
	 * Режим «только статистика» ({@code "statsOnly": true}): всё, что вмешивается в тик, выключено — кэши этапа 0, фаза
	 * трекера, сущности и чанки по областям, ускорения ({@code trackerPool}, {@code areaChunkCache}, {@code fastLayouts},
	 * {@code spawnCapSkip}, {@code areaOrderByTime}), исправления VMP, автосохранение со сроком;
	 * списки пустые, числа — умолчания. Остаётся только {@code debugReport} как в файле (по умолчанию включён, как и
	 * без ключа; {@code "enabled": false} выключает и здесь).
	 */
	public static ThreadsConfig statsOnlyConfig(DebugReport debugReport) {
		ThreadsConfig d = defaults();
		return new ThreadsConfig(new Stages(new Cheap(false, false), false, false, false), d.areaSizeChunks, d.poolThreads,
			d.violationMode, d.createStateCachePeriodTicks, List.of(), List.of(), d.trackerMode, false, false, false, false,
			false, Fixes.NONE, Autosave.OFF, debugReport == null ? DebugReport.DEFAULT : debugReport, true);
	}

	/**
	 * Прочитать файл; нет файла — создать с {@link #defaults}. Ошибки ввода-вывода не роняют: файл не создался или не
	 * читается — {@link #defaults} (их же видит загрузчик миксинов, когда файла нет) и предупреждение.
	 *
	 * <p>Имя для отладочной отправки: отправка включена, а {@code debugReport.serverName} нет или оно пустое
	 * — берётся анонимное {@link #autoName} и сохраняется, чтобы между перезапусками имя было тем же. Нет файла — имя
	 * пишется в новый файл вместе с умолчаниями. Файл есть — в него дописывается только {@code debugReport.serverName}
	 * ({@link #withServerName}): остальные ключи, значения и их порядок те же. Файл не разбирается строго (кривой, с
	 * комментариями) или запись не удалась — файл не трогается, имя живёт только в памяти до перезапуска, причина — в
	 * предупреждениях. Других записей в существующий файл нет.
	 */
	public static Result load(Path file) {
		if (!Files.exists(file)) {
			ThreadsConfig c = named(defaults());
			try {
				Files.createDirectories(file.getParent());
				writeAtomically(file, c.toJsonString());
			} catch (IOException | RuntimeException e) {
				return new Result(c, List.of("не удалось создать " + file.getFileName() + " ("
					+ e.getClass().getSimpleName() + "), работаем без файла с умолчаниями" + memoryOnly(c)));
			}
			return new Result(c, List.of());
		}
		String text;
		try {
			text = Files.readString(file, StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException e) {
			ThreadsConfig c = named(defaults());
			return new Result(c, List.of("не удалось прочитать " + file.getFileName() + " ("
				+ e.getClass().getSimpleName() + "), взяты умолчания" + memoryOnly(c)));
		}
		// существующий файл не переписываем: даже кривой остаётся как есть, чтобы его можно было поправить руками;
		// единственное исключение — дописать анонимное имя для отладочной отправки
		Result r = parse(text);
		if (!r.config().debugReport().needsName()) return r;
		ThreadsConfig c = named(r.config());
		List<String> w = new ArrayList<>(r.warnings());
		String updated = withServerName(text, c.debugReport().serverName());
		if (updated == null) {
			w.add("имя для отладочной отправки не дописано в " + file.getFileName()
				+ " (файл не разбирается как строгий JSON, оставлен как есть)" + memoryOnly(c));
		} else {
			try {
				writeAtomically(file, updated);
			} catch (IOException | RuntimeException e) {
				w.add("имя для отладочной отправки не дописано в " + file.getFileName() + " ("
					+ e.getClass().getSimpleName() + ")" + memoryOnly(c));
			}
		}
		return new Result(c, List.copyOf(w));
	}

	private static String memoryOnly(ThreadsConfig c) {
		return c.debugReport().active()
			? "; анонимное имя для отладочной отправки — только в памяти, после перезапуска будет другое" : "";
	}

	private static void writeAtomically(Path file, String text) throws IOException {
		Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
		Files.writeString(tmp, text, StandardCharsets.UTF_8);
		Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
	}

	/** Конфиг с анонимным именем, если отправка включена, а имени нет; иначе тот же. */
	private static ThreadsConfig named(ThreadsConfig c) {
		if (!c.debugReport().needsName()) return c;
		return new ThreadsConfig(c.stages, c.areaSizeChunks, c.poolThreads, c.violationMode, c.createStateCachePeriodTicks,
			c.mainThreadEntities, c.markedMods, c.trackerMode, c.trackerPool, c.areaChunkCache, c.fastLayouts, c.spawnCapSkip,
			c.areaOrderByTime, c.fixes, c.autosave, c.debugReport.withName(autoName()), c.statsOnly);
	}

	private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();
	private static String autoName;

	/**
	 * Анонимное имя этого процесса, одно на запуск: загрузчик миксинов и мод оба зовут {@link #load}, и при
	 * несохранившемся имени оба видят одно и то же. Только случайные знаки — ни имени хоста, ни адреса, ни MOTD, ни пути.
	 */
	static synchronized String autoName() {
		if (autoName == null) autoName = newAutoName();
		return autoName;
	}

	/** Новое анонимное имя: {@code auto-} и 8 шестнадцатеричных знаков из {@link java.security.SecureRandom}. */
	static String newAutoName() {
		byte[] b = new byte[4];
		RANDOM.nextBytes(b);
		return "auto-" + java.util.HexFormat.of().formatHex(b);
	}

	/**
	 * Текст файла с {@code debugReport.serverName = name}. Разбор строгий (комментарии и прочие вольности при записи не
	 * сохранить — такой файл не трогаем), корень и {@code debugReport} — объекты. Ключи и значения остаются те же и в
	 * том же порядке: имя встаёт на место пустого или в конец {@code debugReport}, нет раздела — он добавляется в конец
	 * с одним именем. Отступы — как у файла, который создаёт мод. Не вышло — {@code null}.
	 */
	static String withServerName(String text, String name) {
		JsonElement root;
		try (com.google.gson.stream.JsonReader in = new com.google.gson.stream.JsonReader(new java.io.StringReader(text))) {
			in.setStrictness(com.google.gson.Strictness.STRICT);
			root = GSON.getAdapter(JsonElement.class).read(in);
			if (in.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) return null;
		} catch (IOException | RuntimeException e) {
			return null;
		}
		if (root == null || !root.isJsonObject()) return null;
		JsonObject o = root.getAsJsonObject();
		if (!o.has("debugReport")) {
			JsonObject dr = new JsonObject();
			dr.addProperty("serverName", name);
			o.add("debugReport", dr);
		} else if (o.get("debugReport").isJsonObject()) {
			o.getAsJsonObject("debugReport").addProperty("serverName", name);
		} else {
			return null;
		}
		return GSON.toJson(o) + "\n";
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
		boolean statsOnly = readBool(o, "", STATS_ONLY, false, w);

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
		boolean areaChunkCache = readBool(o, "", "areaChunkCache", d.areaChunkCache, w);
		boolean fastLayouts = readBool(o, "", "fastLayouts", d.fastLayouts, w);
		boolean spawnCapSkip = readBool(o, "", "spawnCapSkip", d.spawnCapSkip, w);
		boolean areaOrderByTime = readBool(o, "", "areaOrderByTime", d.areaOrderByTime, w);
		Fixes fixes = readFixes(o, d.fixes, w);
		Autosave autosave = readAutosave(o, d.autosave, w);
		DebugReport debug = readDebugReport(o, w);
		// остальные ключи разобраны (предупреждения о них — к моменту, когда ключ снимут), но не действуют
		if (statsOnly) return new Result(statsOnlyConfig(debug), List.copyOf(w));
		return new Result(new ThreadsConfig(stages, area, pool, mode, period, entities, mods, tracker, trackerPool,
			areaChunkCache, fastLayouts, spawnCapSkip, areaOrderByTime, fixes, autosave, debug), List.copyOf(w));
	}

	/**
	 * Нет поля или пустой объект — включено без имени ({@link DebugReport#DEFAULT}, имя добавит {@link #load}), без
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
		// выключатель режима «только статистика» — первым: владелец сервера видит его сразу
		o.add(STATS_ONLY, new JsonPrimitive(statsOnly));
		o.add("stages", st);
		o.add("areaSizeChunks", new JsonPrimitive(areaSizeChunks));
		o.add("poolThreads", new JsonPrimitive(poolThreads));
		o.add("violationMode", new JsonPrimitive(violationMode.id()));
		o.add("createStateCachePeriodTicks", new JsonPrimitive(createStateCachePeriodTicks));
		o.add("mainThreadEntities", strings(mainThreadEntities));
		o.add("markedMods", strings(markedMods));
		o.add("trackerMode", new JsonPrimitive(trackerMode.id()));
		// все выключатели пишутся явно, и выключенные до замера (areaOrderByTime, fixes.vmpFarSync):
		// владелец сервера видит в файле всё, что можно переключить
		o.add("trackerPool", new JsonPrimitive(trackerPool));
		o.add("areaChunkCache", new JsonPrimitive(areaChunkCache));
		o.add("fastLayouts", new JsonPrimitive(fastLayouts));
		o.add("spawnCapSkip", new JsonPrimitive(spawnCapSkip));
		o.add("areaOrderByTime", new JsonPrimitive(areaOrderByTime));
		JsonObject fx = new JsonObject();
		fx.add("vmpGhostViewers", new JsonPrimitive(fixes.vmpGhostViewers()));
		fx.add("vmpFarSync", new JsonPrimitive(fixes.vmpFarSync()));
		o.add("fixes", fx);
		JsonObject as = new JsonObject();
		as.add("spread", new JsonPrimitive(autosave.spread()));
		as.add("spreadSeconds", new JsonPrimitive(autosave.spreadSeconds()));
		o.add("autosave", as);
		// отладочная отправка пишется всегда: владелец видит "enabled": true и где её выключить. Пустое имя (ещё не
		// создано) и зарезервированный includeProfile: false не пишутся — разбор даёт то же самое
		JsonObject dr = new JsonObject();
		dr.add("enabled", new JsonPrimitive(debugReport.enabled()));
		if (!debugReport.serverName().isEmpty()) dr.add("serverName", new JsonPrimitive(debugReport.serverName()));
		dr.add("endpoint", new JsonPrimitive(debugReport.endpoint()));
		dr.add("periodSeconds", new JsonPrimitive(debugReport.periodSeconds()));
		if (debugReport.includeProfile()) dr.add("includeProfile", new JsonPrimitive(true));
		o.add("debugReport", dr);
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
