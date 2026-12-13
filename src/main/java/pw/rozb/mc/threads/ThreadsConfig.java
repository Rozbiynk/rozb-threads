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
 * недопустимое значение сервер не роняет: берётся умолчание, причина — в {@link Result#warnings} (по-русски, без
 * содержимого файла: только имя поля и что сделано). Смена — перезапуск.
 *
 * <p>{@code trackerPool} — в режиме {@code compute} тик трекеров зоны и обход шага 0 фазы трекера идут в пуле
 * ({@code TrackerPhase}).
 *
 * <p>{@code areaChunkCache} — кэш чанков потока области 64×64 вместо памятки на 4 записи и чтение чанка на входе
 * {@code Level.getChunk}, мимо обёртки C2ME ({@code AreaChunkMemo}, {@code AreaLevelChunkMixin}).
 *
 * <p>{@code fastLayouts} — раскладка чанков по областям пересобирается, только когда сменились записанные чанки
 * ({@code AreaLayout}), а проверка скорости сущностей перед раскладкой сущностей идёт в пуле ({@code AreaEntities}).
 *
 * <p>{@code spawnCapSkip} — чанк спавна получает только категории, которые ещё может пропустить лимит на игрока;
 * заведомо пустые проверки не идут ({@code AreaSpawnSkip}, только с VMP).
 *
 * <p>{@code globalMobCap} (по умолчанию {@code false}) — поверх лимита области и лимита на игрока соблюдать общий
 * ванильный лимит мобов мира. Удерживает число мобов на ванильном уровне (экономит память при ограниченной куче), но
 * при большой ферме мобов спавн у остальных игроков снова может глохнуть, как в ванили.
 *
 * <p>{@code areaOrderByTime} (не мерился, выключен) — области фазы сущностей раздаются пулу по времени, которое каждая
 * заняла на прошлом тике (с соседями по замку 3×3), а не по числу сущностей ({@code AreaOrder.byTime}).
 *
 * <p>{@code autosave} — плановое автосохранение чанков проходом со сроком (документацию проекта
 * «Автосохранение»): {@code spread} — выключатель, {@code spreadSeconds} — срок прохода. Увеличивает окно возможной
 * потери блоков при аварийном падении сервера на {@code spreadSeconds} секунд.
 *
 * <p>{@code debugReport} (выключён по умолчанию, opt-in) — отладочный режим с отправкой пачек на наш сервер
 * (документацию проекта). Когда владелец включает {@code "enabled": true} без {@code serverName},
 * {@link #load} читает или создаёт анонимное имя {@code auto-} и 8 случайных шестнадцатеричных знаков в отдельном
 * файле {@value #INSTANCE_ID_FILE} рядом с конфигом, не изменяя пользовательский {@code config.json}.
 *
 * <p>{@code statsOnly} (по умолчанию {@code false}) — режим «только статистика»: мод в тик не вмешивается, все
 * остальные ключи файла, кроме {@code debugReport}, не действуют ({@link #statsOnlyConfig}). Нужен, чтобы
 * собрать на чужом сервере замер «до» тем же отправщиком: ставят мод с ключом и {@code "debugReport": {"enabled": true}},
 * через неделю снимают {@code statsOnly}. Его видят и загрузчик миксинов (тот же разбор — ни одного миксина), и {@code DryRunGate}.
 *
 * <p>Ключи {@code fixes.asyncLockOrder} (исправление Async, убрано по ) и {@code spawnInEntities} (конвейер
 * спавна, убран по ) разбор пропускает молча; {@code dryRun} читает {@code DryRunGate}.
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
	boolean globalMobCap,
	boolean areaOrderByTime,
	Fixes fixes,
	Autosave autosave,
	DebugReport debugReport,
	boolean statsOnly
) {
	/** Ключ режима «только статистика» ({@link #statsOnlyConfig}). */
	public static final String STATS_ONLY = "statsOnly";
	/** Файл рядом с {@code config.json}, где хранится сгенерированное анонимное имя {@code auto-xxxxxxxx}. */
	public static final String INSTANCE_ID_FILE = ".instance-id";
	/** Служебная пометка в разделе {@code autosave} генерируемого конфига. */
	public static final String AUTOSAVE_NOTE = "Увеличивает окно возможной потери блоков, сущностей и данных игроков "
		+ "при аварийном падении сервера на spreadSeconds секунд (на /save-all, выход игрока и штатную остановку не влияет)";

	/** Конфиг без режима «только статистика» (с {@code globalMobCap}). */
	public ThreadsConfig(Stages stages, int areaSizeChunks, int poolThreads, ViolationMode violationMode,
			int createStateCachePeriodTicks, List<String> mainThreadEntities, List<String> markedMods, TrackerMode trackerMode,
			boolean trackerPool, boolean areaChunkCache, boolean fastLayouts, boolean spawnCapSkip, boolean globalMobCap,
			boolean areaOrderByTime, Fixes fixes, Autosave autosave, DebugReport debugReport) {
		this(stages, areaSizeChunks, poolThreads, violationMode, createStateCachePeriodTicks, mainThreadEntities, markedMods,
			trackerMode, trackerPool, areaChunkCache, fastLayouts, spawnCapSkip, globalMobCap, areaOrderByTime, fixes, autosave,
			debugReport, false);
	}

	/** Совместимый конструктор без {@code globalMobCap} (берёт {@code false}) и без {@code statsOnly}. */
	public ThreadsConfig(Stages stages, int areaSizeChunks, int poolThreads, ViolationMode violationMode,
			int createStateCachePeriodTicks, List<String> mainThreadEntities, List<String> markedMods, TrackerMode trackerMode,
			boolean trackerPool, boolean areaChunkCache, boolean fastLayouts, boolean spawnCapSkip,
			boolean areaOrderByTime, Fixes fixes, Autosave autosave, DebugReport debugReport) {
		this(stages, areaSizeChunks, poolThreads, violationMode, createStateCachePeriodTicks, mainThreadEntities, markedMods,
			trackerMode, trackerPool, areaChunkCache, fastLayouts, spawnCapSkip, false, areaOrderByTime, fixes, autosave,
			debugReport, false);
	}

	public static final int AREA_MIN = 1, AREA_MAX = 64;
	public static final int POOL_MIN = 1, POOL_MAX = 64;
	/** {@code poolThreads: 0} — размер пула по числу потоков процессора ({@link #autoPool}). */
	public static final int POOL_AUTO = 0;

	/**
	 * Пул по числу потоков процессора: три четверти, остальное — главному потоку, сборщику мусора и загрузке чанков.
	 * По замерам 2026-11-27: на 6 потоках пул 4, на 8 пул 6 уже ничего не добавляет к пулу 4, на 16 пул 12 даёт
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

	/** Дешёвые правки этапа 0: четыре независимых флага. */
	public record Cheap(boolean createStateCache, boolean axiomPermCache, boolean invRestoreCache, boolean ledgerFastLog) {
		/** Совместимый конструктор без {@code invRestoreCache} и {@code ledgerFastLog}. */
		public Cheap(boolean createStateCache, boolean axiomPermCache) {
			this(createStateCache, axiomPermCache, true, true);
		}

		/** Совместимый конструктор без {@code ledgerFastLog}. */
		public Cheap(boolean createStateCache, boolean axiomPermCache, boolean invRestoreCache) {
			this(createStateCache, axiomPermCache, invRestoreCache, true);
		}

		public boolean any() {
			return createStateCache || axiomPermCache || invRestoreCache || ledgerFastLog;
		}
	}

	/**
	 * Исправления чужих модов (не этапы плана): каждое — отдельный выключатель. Разбор — документацию проекта.
	 * {@code vmpGhostViewers} (по умолчанию включено) — при уходе игрока из мира снять его со всех трекеров сущностей (VMP
	 * снимает только со своих, и вышедший игрок остаётся в {@code seenBy}); ставится только при VMP. {@code vmpFarSync}
	 * (по умолчанию выключено, ждёт проверки на стенде) — сущность вне зоны симуляции, у которой есть зрители и чья
	 * позиция у клиентов отстала от серверной (телепорт, отбрасывание, последние шаги у границы зоны), получает
	 * {@code sendChanges} с {@code needsSync} — у VMP и в фазе трекера («Б»); ставится только при
	 * VMP.
	 */
	public record Fixes(boolean vmpGhostViewers, boolean vmpFarSync) {
		/** Всё выключено. */
		public static final Fixes NONE = new Fixes(false, false);
		public static final Fixes DEFAULT = new Fixes(true, false);
	}

	/**
	 * Плановое автосохранение со сроком: изменённые чанки, чанки сущностей ({@code spreadEntities}) и данные игроков
	 * ({@code spreadPlayers}) пишутся не одним тиком, а равномерно за {@code spreadSeconds} секунд, а запись файлов
	 * игроков и {@code level.dat} ({@code asyncFiles}) выносится на фоновый I/O-поток. Цена — эти сроки добавляются
	 * к окну потери данных при аварийном падении сервера. Остановка, {@code /save-all}, выгрузка чанка и выход игрока —
	 * по ванили с барьером фоновой очереди. Смена — перезапуск (миксины ставятся только при включённых флагах).
	 */
	public record Autosave(boolean spread, int spreadSeconds, boolean spreadEntities, boolean spreadPlayers,
			boolean asyncFiles) {
		public static final int SECONDS_MIN = 1, SECONDS_MAX = 240, SECONDS_DEFAULT = 30;
		public static final Autosave OFF = new Autosave(false, SECONDS_DEFAULT, true, true, false);
		public static final Autosave DEFAULT = new Autosave(true, SECONDS_DEFAULT, true, true, true);

		/** Совместимый конструктор: включает растяжку сущностей, игроков и фоновую запись файлов. */
		public Autosave(boolean spread, int spreadSeconds) {
			this(spread, spreadSeconds, true, true, true);
		}

		/** Совместимый конструктор без {@code asyncFiles} (берёт {@code true}). */
		public Autosave(boolean spread, int spreadSeconds, boolean spreadEntities, boolean spreadPlayers) {
			this(spread, spreadSeconds, spreadEntities, spreadPlayers, true);
		}
	}

	/**
	 * Отладочный режим (документацию проекта): сводки тика и события пачкой раз в {@code periodSeconds}
	 * секунд на {@code endpoint}, при сбое — сразу. Включён по умолчанию , выключает {@code "enabled": false}.
	 * Ключа нет: сервер узнаём по имени {@code serverName}; нет имени — {@link ThreadsConfig#load} создаёт анонимное
	 * {@code auto-xxxxxxxx} ({@link #needsName}). Негодное имя, вписанное владельцем, выключает отправку.
	 * {@code includeProfile} — зарезервировано: профиль spark не собирается и не отправляется.
	 * {@code spoolMaxMegabytes} — предел размера спула пачек на диске (0 — спул выключен), {@code spoolMaxDays} —
	 * сколько дней пачки лежат в спуле; {@code slowTickMillis} и {@code slowAutosaveMillis} — после скольких миллисекунд
	 * тик и автосохранение считаются медленными и попадают в отчёт.
	 */
	public record DebugReport(boolean enabled, String serverName, String endpoint, int periodSeconds, boolean includeProfile,
			int spoolMaxMegabytes, int spoolMaxDays, int slowTickMillis, int slowAutosaveMillis) {
		public static final String ENDPOINT_DEFAULT = "https://threads.rozb.pw/api/report";
		public static final int PERIOD_MIN = 60, PERIOD_MAX = 3600, PERIOD_DEFAULT = 300;
		public static final int SPOOL_MB_MIN = 0, SPOOL_MB_MAX = 512, SPOOL_MB_DEFAULT = 32;
		public static final int SPOOL_DAYS_MIN = 1, SPOOL_DAYS_MAX = 30, SPOOL_DAYS_DEFAULT = 7;
		public static final int SLOW_MS_MIN = 200, SLOW_MS_MAX = 60000, SLOW_TICK_MS_DEFAULT = 500,
			SLOW_AUTOSAVE_MS_DEFAULT = 2000;
		public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.-]{1,40}");
		/** Анонимное имя, которое создаёт мод: {@code auto-} и 8 случайных шестнадцатеричных знаков. */
		public static final Pattern AUTO_NAME = Pattern.compile("auto-[0-9a-f]{8}");
		/** Выключено ({@code "enabled": false}): ни потока, ни сети. */
		public static final DebugReport OFF = new DebugReport(false, "", ENDPOINT_DEFAULT, PERIOD_DEFAULT, false,
			SPOOL_MB_DEFAULT, SPOOL_DAYS_DEFAULT, SLOW_TICK_MS_DEFAULT, SLOW_AUTOSAVE_MS_DEFAULT);
		/** Умолчание: выключено (opt-in); включается явно через {@code "enabled": true}. */
		public static final DebugReport DEFAULT = OFF;
		private static final Set<String> FIELDS = Set.of("enabled", "serverName", "endpoint", "periodSeconds", "includeProfile",
			"spoolMaxMegabytes", "spoolMaxDays", "slowTickMillis", "slowAutosaveMillis");

		/** Включено, но имени нет: до отправки нужно анонимное имя ({@link ThreadsConfig#load}). */
		public boolean needsName() {
			return enabled && serverName.isEmpty();
		}

		/** Отправка идёт: включено и есть имя. */
		public boolean active() {
			return enabled && !serverName.isEmpty();
		}

		public DebugReport withName(String name) {
			return new DebugReport(enabled, name, endpoint, periodSeconds, includeProfile,
				spoolMaxMegabytes, spoolMaxDays, slowTickMillis, slowAutosaveMillis);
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

	/** {@code soft} — нарушение считается и пишется в лог; {@code strict} — исключение (стенд). */
	public enum ViolationMode {
		SOFT, STRICT;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * Режим этапа 1 (фаза трекера, выключатель {@code stages.tracker}). {@code compute} — параллельно только вычисление
	 * (кто кого должен видеть), изменение трекеров и отправка пакетов — на главном потоке в порядке VMP; {@code full} —
	 * три шага по : трекер и его {@code ServerEntity} на каждом шаге принадлежат одному потоку,
	 * пакеты уходят из рабочих потоков; {@code sequential} — исходный путь VMP без пула, только замер фазы и проверка
	 * инвариантов (для сравнения на стенде).
	 */
	public enum TrackerMode {
		COMPUTE, SEQUENTIAL;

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
	// spawnInEntities (конвейер спавна, убран по ) в старых файлах остаётся — знаком, чтобы не было
	// предупреждения, но не читается
	private static final Set<String> KNOWN = Set.of("stages", "areaSizeChunks", "poolThreads", "violationMode",
		"createStateCachePeriodTicks", "mainThreadEntities", "markedMods", "dryRun", "trackerMode", "trackerPool", "spawnInEntities", "areaChunkCache",
		"fastLayouts", "spawnCapSkip", "globalMobCap", "areaOrderByTime", "fixes", "autosave", "debugReport", STATS_ONLY);

	/**
	 * Умолчания мода, одни для всех серверов — тот же набор, что на живом (живом конфиге):
	 * кэши этапа 0, фаза трекера {@code compute} с пулом, сущности и чанки по областям (этап 2) с ускорениями
	 * {@code areaChunkCache}, {@code fastLayouts}, {@code spawnCapSkip}, исправление VMP {@code vmpGhostViewers},
	 * автосохранение со сроком 30 с; область 8 чанков, пул по числу потоков процессора, нарушения {@code soft}. Выключено
	 * то, что на замере хуже, ещё не мерилось или меняется по желанию владельца: этап блоков, {@code globalMobCap},
	 * {@code areaOrderByTime}, {@code vmpFarSync}, отладочная отправка {@code debugReport} (opt-in). Части, конфликтующие
	 * с загруженными модами, снимают {@link ThreadsConflicts} и {@link AreaAsyncGuard}. Так мод работает и без файла, и с
	 * кривым файлом; от них же недостающие поля файла берут значения.
	 */
	public static ThreadsConfig defaults() {
		return new ThreadsConfig(new Stages(new Cheap(true, true, true, true), true, true, false),
			8, POOL_AUTO, ViolationMode.SOFT, 2, List.of(), List.of(), TrackerMode.COMPUTE,
			true, true, true, true, false, false, Fixes.DEFAULT, Autosave.DEFAULT, DebugReport.DEFAULT, false);
	}

	/**
	 * Режим «только статистика» ({@code "statsOnly": true}): всё, что вмешивается в тик, выключено — кэши этапа 0, фаза
	 * трекера, сущности и чанки по областям, ускорения ({@code trackerPool}, {@code areaChunkCache}, {@code fastLayouts},
	 * {@code spawnCapSkip}, {@code globalMobCap}, {@code areaOrderByTime}), исправления VMP, автосохранение со сроком;
	 * списки пустые, числа — умолчания. Остаётся только {@code debugReport} как в файле (по умолчанию выключен; включается
	 * через {@code "enabled": true}).
	 */
	public static ThreadsConfig statsOnlyConfig(DebugReport debugReport) {
		ThreadsConfig d = defaults();
		return new ThreadsConfig(new Stages(new Cheap(false, false, false, false), false, false, false), d.areaSizeChunks, d.poolThreads,
			d.violationMode, d.createStateCachePeriodTicks, List.of(), List.of(), d.trackerMode, false, false, false, false,
			false, false, Fixes.NONE, Autosave.OFF, debugReport == null ? DebugReport.DEFAULT : debugReport, true);
	}

	/**
	 * Прочитать файл; нет файла — создать с {@link #defaults}. Ошибки ввода-вывода не роняют: файл не создался или не
	 * читается — {@link #defaults} (их же видит загрузчик миксинов, когда файла нет) и предупреждение.
	 *
	 * <p>Существующий {@code config.json} мод никогда не перезаписывает. Если владелец явно включил
	 * {@code debugReport.enabled: true} без {@code serverName}, анонимное имя {@link #autoName} читается из отдельного
	 * файла {@value #INSTANCE_ID_FILE} рядом с конфигом (или создаётся и сохраняется туда); при ошибке записи имя живёт
	 * только в памяти до перезапуска, причина — в предупреждениях.
	 */
	public static Result load(Path file) {
		if (!Files.exists(file)) {
			ThreadsConfig c = defaults();
			try {
				Files.createDirectories(file.getParent());
				writeAtomically(file, c.toJsonString());
			} catch (IOException | RuntimeException e) {
				return new Result(c, List.of("не удалось создать " + file.getFileName() + " ("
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
		Result r = parse(text);
		if (!r.config().debugReport().needsName()) return r;
		return resolveInstanceId(file, r);
	}

	/** Прочитать сохранённое анонимное имя из {@value #INSTANCE_ID_FILE} без создания файла; нет или кривое — {@code null}. */
	public static String readInstanceId(Path configFile) {
		try {
			Path idFile = configFile.resolveSibling(INSTANCE_ID_FILE);
			if (!Files.isRegularFile(idFile)) return null;
			String saved = Files.readString(idFile, StandardCharsets.UTF_8).strip();
			return DebugReport.AUTO_NAME.matcher(saved).matches() ? saved : null;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	private static Result resolveInstanceId(Path configFile, Result r) {
		String saved = readInstanceId(configFile);
		if (saved != null) return new Result(withDebugName(r.config(), saved), r.warnings());
		String name = autoName();
		ThreadsConfig c = withDebugName(r.config(), name);
		List<String> w = new ArrayList<>(r.warnings());
		Path idFile = configFile.resolveSibling(INSTANCE_ID_FILE);
		try {
			if (idFile.getParent() != null) Files.createDirectories(idFile.getParent());
			writeAtomically(idFile, name + "\n");
		} catch (IOException | RuntimeException e) {
			w.add("имя для отладочной отправки не сохранено в " + INSTANCE_ID_FILE + " ("
				+ e.getClass().getSimpleName() + ")" + memoryOnly(c));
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

	/** Конфиг с заданным {@code debugReport.serverName}. */
	public static ThreadsConfig withDebugName(ThreadsConfig c, String name) {
		return new ThreadsConfig(c.stages, c.areaSizeChunks, c.poolThreads, c.violationMode, c.createStateCachePeriodTicks,
			c.mainThreadEntities, c.markedMods, c.trackerMode, c.trackerPool, c.areaChunkCache, c.fastLayouts, c.spawnCapSkip,
			c.globalMobCap, c.areaOrderByTime, c.fixes, c.autosave, c.debugReport.withName(name), c.statsOnly);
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
		boolean globalMobCap = readBool(o, "", "globalMobCap", d.globalMobCap, w);
		boolean areaOrderByTime = readBool(o, "", "areaOrderByTime", d.areaOrderByTime, w);
		Fixes fixes = readFixes(o, d.fixes, w);
		Autosave autosave = readAutosave(o, d.autosave, w);
		DebugReport debug = readDebugReport(o, w);
		// остальные ключи разобраны (предупреждения о них — к моменту, когда ключ снимут), но не действуют
		if (statsOnly) return new Result(statsOnlyConfig(debug), List.copyOf(w));
		return new Result(new ThreadsConfig(stages, area, pool, mode, period, entities, mods, tracker, trackerPool,
			areaChunkCache, fastLayouts, spawnCapSkip, globalMobCap, areaOrderByTime, fixes, autosave, debug, false),
			List.copyOf(w));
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
					readBool(c, "stages.cheap", "axiomPermCache", def.cheap.axiomPermCache, w),
					readBool(c, "stages.cheap", "invRestoreCache", def.cheap.invRestoreCache, w),
					readBool(c, "stages.cheap", "ledgerFastLog", def.cheap.ledgerFastLog, w));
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

	public JsonObject toJson() {
		JsonObject cheap = new JsonObject();
		cheap.add("createStateCache", new JsonPrimitive(stages.cheap.createStateCache));
		cheap.add("axiomPermCache", new JsonPrimitive(stages.cheap.axiomPermCache));
		cheap.add("invRestoreCache", new JsonPrimitive(stages.cheap.invRestoreCache));
		cheap.add("ledgerFastLog", new JsonPrimitive(stages.cheap.ledgerFastLog));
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
		o.add("globalMobCap", new JsonPrimitive(globalMobCap));
		o.add("areaOrderByTime", new JsonPrimitive(areaOrderByTime));
		JsonObject fx = new JsonObject();
		fx.add("vmpGhostViewers", new JsonPrimitive(fixes.vmpGhostViewers()));
		fx.add("vmpFarSync", new JsonPrimitive(fixes.vmpFarSync()));
		o.add("fixes", fx);
		JsonObject as = new JsonObject();
		as.add("_note", new JsonPrimitive(AUTOSAVE_NOTE));
		as.add("spread", new JsonPrimitive(autosave.spread()));
		as.add("spreadSeconds", new JsonPrimitive(autosave.spreadSeconds()));
		as.add("spreadEntities", new JsonPrimitive(autosave.spreadEntities()));
		as.add("spreadPlayers", new JsonPrimitive(autosave.spreadPlayers()));
		as.add("asyncFiles", new JsonPrimitive(autosave.asyncFiles()));
		o.add("autosave", as);
		// отладочная отправка пишется всегда: владелец видит "enabled": false и где её включить. Пустое имя (ещё не
		// создано) и зарезервированный includeProfile: false не пишутся — разбор даёт то же самое
		JsonObject dr = new JsonObject();
		dr.add("enabled", new JsonPrimitive(debugReport.enabled()));
		if (!debugReport.serverName().isEmpty()) dr.add("serverName", new JsonPrimitive(debugReport.serverName()));
		dr.add("endpoint", new JsonPrimitive(debugReport.endpoint()));
		dr.add("periodSeconds", new JsonPrimitive(debugReport.periodSeconds()));
		dr.add("spoolMaxMegabytes", new JsonPrimitive(debugReport.spoolMaxMegabytes()));
		dr.add("spoolMaxDays", new JsonPrimitive(debugReport.spoolMaxDays()));
		dr.add("slowTickMillis", new JsonPrimitive(debugReport.slowTickMillis()));
		dr.add("slowAutosaveMillis", new JsonPrimitive(debugReport.slowAutosaveMillis()));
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
