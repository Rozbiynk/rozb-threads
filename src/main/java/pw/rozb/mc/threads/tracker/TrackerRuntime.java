package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.config.Config;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageLevelManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ItemFrame;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsConfig;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.debugreport.DebugReporter;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;

/**
 * Этап 1 — общее для всех миров: настройки фазы трекера, пул, состояние этапа, карантин трекеров, отладка стенда.
 * Всё, кроме пула и отметок при старте, трогает только главный поток.
 *
 * <p>Состояние «работает» ставится при старте сервера, только если: этап включён в конфиге; VMP загружен, его версия —
 * та, под которую написан порт цикла ({@value #VMP_VERSION}, иначе нужно {@code -Drozb.threads.tracker.anyVmp=true}),
 * его трекер включён ({@code use_optimized_entity_tracking}); миксины фазы применились. Иначе фаза всегда идёт
 * исходным путём VMP, в сводке — причина.
 *
 * <p>Ошибка или таймаут в параллельной части: тик доделывается на главном потоке, этап до перезапуска выключается
 * («выключен после ошибки»), дальше — исходный путь VMP. Трекеры, которые зависший рабочий взял и не отпустил
 * (только режим {@code full}, шаги 2–3), стоят в карантине: пока рабочий их не отпустит, фаза идёт портом цикла VMP в
 * обход них (их не тикают и не меняют им зрителей), затем — исходным путём.
 */
public final class TrackerRuntime {
	/** Версия VMP, с которой сверены поля, методы и порт цикла {@code NearbyEntityTracking.tick0}. */
	//#if MC>=26.3
	public static final String VMP_VERSION = "0.2.0+beta.7.238+26.3";
	//#else
	//$ public static final String VMP_VERSION = "0.2.0+beta.7.236+26.2";
	//#endif
	/** Сколько ждать барьер после своей доли, мс (свойство JVM для стенда). */
	static final long TIMEOUT_MS = Long.getLong("rozb.threads.tracker.timeoutMs", 5000L);
	/**
	 * Порог: меньше пар «игрок — трекер» в прошлом тике мира — фаза идёт исходным путём без пула (раздача и барьер
	 * дороже самой работы). Свойство JVM для стенда; 0 — всегда параллельно.
	 */
	static final int MIN_PAIRS = Integer.getInteger("rozb.threads.tracker.minPairs", 2000);
	private static final boolean STRICT_VMP_VERSION = Boolean.getBoolean("rozb.threads.tracker.strictVmpVersion");
	/**
	 * Сколько рабочий пула ждёт следующий шаг активно, прежде чем заснуть, мкс ({@link TrackerPool}); свойство JVM
	 * стенда, 0 (по умолчанию) — сразу засыпает, как раньше.
	 */
	static final long SPIN_MICROS = Math.max(0, Math.min(2000, Long.getLong("rozb.threads.tracker.spinMicros", 0L)));

	private static final TrackerStats STATS = ThreadsState.tracker();
	private static final AtomicInteger EPOCH = new AtomicInteger();
	private static final Map<ChunkMap.TrackedEntity, Quarantined> QUARANTINE = new IdentityHashMap<>();
	private static final java.util.List<TrackerPhase> PHASES = new java.util.ArrayList<>();
	private static volatile boolean configured;
	private static volatile ThreadsConfig.TrackerMode mode = ThreadsConfig.TrackerMode.COMPUTE;
	private static volatile int poolSize = 4;
	private static volatile boolean strict;
	private static volatile TrackerPool pool;
	private static volatile String modeNote = "";
	private static volatile boolean polymerOk = true;
	private static final TrackerDebug DEBUG = TrackerDebug.fromSystemProperties();

	private static MethodHandle polymerHolders, polymerRidden;
	private static Class<?> polymerEntity;

	private record Quarantined(IntPredicate settled, int index) {
	}

	private TrackerRuntime() {
	}

	public static TrackerStats stats() {
		return STATS;
	}

	public static void configure(ThreadsConfig c) {
		// выключатель и режим — те, по которым ставились миксины (файл могли поправить между загрузкой миксинов и
		// инициализацией мода): иначе режим full пошёл бы без своих миксинов flush и замка
		ThreadsConfig g = TrackerGate.loaded();
		boolean on = c.stages().tracker() && (g == null || g.stages().tracker());
		ThreadsConfig.TrackerMode m = g != null && g.stages().tracker() ? g.trackerMode() : c.trackerMode();
		if (g != null && (g.stages().tracker() != c.stages().tracker() || g.trackerMode() != c.trackerMode())) {
			RozbThreads.LOG.warn("Фаза трекера: конфиг изменился после загрузки миксинов — берутся значения загрузки "
				+ "(этап {}, режим {})", on ? "включён" : "выключен", m.id());
		}
		// full — режим стенда: без свойства JVM он сразу превращается в compute (миксины full тогда и не ставились)
		TrackerGate.Mode r = TrackerGate.resolve(m, TrackerGate.allowFullProperty(), true, true);
		if (on && !r.note().isEmpty()) RozbThreads.LOG.warn("Фаза трекера: {}", r.note());
		modeNote = r.note();
		mode = r.mode();
		poolSize = c.effectivePoolThreads();
		strict = c.violationMode() == ThreadsConfig.ViolationMode.STRICT;
		// "trackerPool": true включает обе части сразу (по отдельности они главный поток не разгружают: каждая
		// перекладывает промахи кэша в соседний шаг); свойства JVM — по отдельности, для стенда
		poolTick = c.trackerPool() || Boolean.getBoolean(POOL_TICK_PROPERTY);
		poolStep0 = c.trackerPool() || Boolean.getBoolean(POOL_STEP0_PROPERTY);
		configured = on;
		STATS.configure(configured, mode, poolSize);
		STATS.pooling(c.trackerPool(), poolTick, poolStep0);
	}

	/** Свойство JVM стенда: тик трекеров зоны в пуле (как {@code "trackerPool": true}, но без шага 0). */
	static final String POOL_TICK_PROPERTY = "rozb.threads.tracker.poolTick";
	/** Свойство JVM стенда: обход шага 0 в пуле (как {@code "trackerPool": true}, но без тика трекеров). */
	static final String POOL_STEP0_PROPERTY = "rozb.threads.tracker.poolStep0";
	private static volatile boolean poolTick, poolStep0;

	/** Режим {@code compute}: тик трекеров зоны ({@code tryTick}, {@code updatePosition}) — в пуле, пакеты — через буфер. */
	static boolean poolTick() {
		return poolTick;
	}

	/** Обход шага 0 (позиции сущностей, номера, признаки) — в пуле. */
	static boolean poolStep0() {
		return poolStep0;
	}

	public static boolean configured() {
		return configured;
	}

	public static ThreadsConfig.TrackerMode mode() {
		return mode;
	}

	static boolean strict() {
		return strict;
	}

	static TrackerPool pool() {
		return pool;
	}

	/**
	 * Пул фазы трекера для другой работы главного потока вне фазы (счёт мобов для спавна): шаг с барьером, пока
	 * главный поток ждёт. {@code null}, если пула нет или он остановлен после ошибки. Шаг такой работы, не дошедший до
	 * барьера, пул останавливает — вызывающий сообщает об этом через {@link #sharedStepFailed}.
	 */
	public static TrackerPool sharedPool() {
		TrackerPool p = pool;
		return p == null || p.dead() ? null : p;
	}

	static TrackerDebug debug() {
		return DEBUG;
	}

	static int nextEpoch() {
		int e = EPOCH.incrementAndGet();
		if (e == Integer.MAX_VALUE) EPOCH.set(1);
		return e;
	}

	/** Проверки при старте сервера (главный поток, {@code SERVER_STARTED}): можно ли включать параллельную фазу. */
	public static void onServerStarted() {
		if (!configured) return;
		FabricLoader fl = FabricLoader.getInstance();
		var vmp = fl.getModContainer("vmp");
		if (vmp.isEmpty()) {
			STATS.state(TrackerStats.State.VMP_ABSENT, "VMP не загружен — трекер ванильный, этап не включается");
			RozbThreads.LOG.info("Фаза трекера: VMP не найден — этап 1 не включается, трекер ванильный");
			return;
		}
		String version = vmp.get().getMetadata().getVersion().getFriendlyString();
		boolean versionDiffers = !VMP_VERSION.equals(version);
		if (versionDiffers && STRICT_VMP_VERSION) {
			STATS.state(TrackerStats.State.VMP_VERSION, "VMP " + version + ", порт цикла сверен с " + VMP_VERSION);
			RozbThreads.LOG.warn("Фаза трекера: VMP {} вместо {} (строгая проверка версии) — этап не включается",
				version, VMP_VERSION);
			return;
		}
		boolean vmpTrackingOn;
		try {
			vmpTrackingOn = Config.USE_OPTIMIZED_ENTITY_TRACKING;
		} catch (LinkageError e) {
			STATS.state(TrackerStats.State.VMP_VERSION, "VMP " + version + ": не читается Config.USE_OPTIMIZED_ENTITY_TRACKING (" + e + ")");
			RozbThreads.LOG.warn("Фаза трекера: VMP {} несовместим — не читается Config.USE_OPTIMIZED_ENTITY_TRACKING ({}), этап не включается",
				version, e.toString());
			return;
		}
		if (!vmpTrackingOn) {
			STATS.state(TrackerStats.State.VMP_TRACKING_OFF, "use_optimized_entity_tracking=false — фаза идёт ванильным путём");
			RozbThreads.LOG.info("Фаза трекера: трекер VMP выключен в его конфиге (use_optimized_entity_tracking=false) — "
				+ "этап 1 не включается");
			return;
		}
		String problem = TrackerGate.mixinProblem();
		if (problem.isEmpty()) problem = checkInterfaces();
		if (problem.isEmpty()) problem = checkVmpSignatures();
		if (!problem.isEmpty()) {
			STATS.state(versionDiffers ? TrackerStats.State.VMP_VERSION : TrackerStats.State.NOT_APPLIED,
				(versionDiffers ? "VMP " + version + ": " : "") + problem);
			RozbThreads.LOG.warn("Фаза трекера: {} (VMP {}) — этап не включается, трекер VMP как без мода", problem, version);
			return;
		}
		if (versionDiffers) {
			RozbThreads.LOG.warn("Фаза трекера: версия VMP {} отличается от проверенной {}, но миксины и сигнатуры "
				+ "совпали — этап 1 включается", version, VMP_VERSION);
		}
		// структуры трекера посреди фазы менять некому: сущности тикает главный поток или области этапа 2, а те начало и
		// конец отслеживания отдают главному потоку на барьер — монитор ChunkMap фазе не нужен
		initPolymer(fl);
		if (mode == ThreadsConfig.TrackerMode.FULL) {
			// цели миксинов full грузятся лениво (первое соединение, первая сущность): загрузить сейчас, тогда загрузчик
			// миксинов уже отметил, на месте ли их точки (ThreadsMixinPlugin.postApply)
			for (String c : new String[] {"net.minecraft.server.network.ServerCommonPacketListenerImpl",
					"net.minecraft.server.level.ServerEntity"}) {
				try {
					Class.forName(c);
				} catch (ClassNotFoundException | LinkageError e) {
					RozbThreads.LOG.warn("Фаза трекера: класс {} не загрузился ({})", c, e.toString());
				}
			}
		}
		TrackerGate.Mode r = TrackerGate.resolve(mode, TrackerGate.allowFullProperty(), TrackerGate.fullMixinsOk(), polymerOk);
		if (!r.note().isEmpty() && r.mode() != mode) RozbThreads.LOG.warn("Фаза трекера: {}", r.note());
		if (r.mode() != mode) {
			mode = r.mode();
			modeNote = r.note();
			STATS.configure(true, mode, poolSize);
		}
		if (mode != ThreadsConfig.TrackerMode.SEQUENTIAL) {
			pool = new TrackerPool(poolSize, "rozb-threads-tracker-", DEBUG.any() ? DEBUG : null, SPIN_MICROS * 1000L);
		}
		STATS.state(TrackerStats.State.ACTIVE, modeNote);
		ThreadsState.refresh();
		RozbThreads.LOG.info("Фаза трекера: этап 1 включён, режим {}, пул {} потоков, порог {} пар, таймаут барьера {} мс, "
			+ "ожидание рабочих между шагами {} мкс, проверка инвариантов — {}{}", mode.id(),
			mode == ThreadsConfig.TrackerMode.SEQUENTIAL ? 0 : poolSize, MIN_PAIRS, TIMEOUT_MS, SPIN_MICROS,
			strict ? "каждый тик (strict)" : "раз в " + TrackerCheck.SOFT_PERIOD + " тиков (soft)",
			DEBUG.any() ? "; ОТЛАДКА: " + DEBUG.describe() : "");
	}

	/** Миксины-аксессоры: класс VMP и {@code TrackedEntity} реализуют наши интерфейсы, иначе миксин не встал. */
	private static String checkInterfaces() {
		try {
			Class<?> net = Class.forName("com.ishland.vmp.common.playerwatching.NearbyEntityTracking");
			if (!TrackerHost.class.isAssignableFrom(net)) return "нет обёртки NearbyEntityTracking.tick";
			if (!pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess.class.isAssignableFrom(net)) {
				return "нет доступа к полям NearbyEntityTracking";
			}
			if (!TrackerSlot.class.isAssignableFrom(ChunkMap.TrackedEntity.class)) return "нет доступа к полям TrackedEntity";
			if (!pw.rozb.mc.threads.mixin.tracker.TrackerChunkMapAccess.class.isAssignableFrom(ChunkMap.class)) {
				return "нет доступа к ChunkMap.entityMap";
			}
			return "";
		} catch (ClassNotFoundException | LinkageError e) {
			return "класс VMP не загрузился: " + e;
		}
	}

	/**
	 * Проверка всех классов и методов VMP, которые вызывает порт цикла {@link TrackerPhase}: если VMP обновился и
	 * переименовал/сменил сигнатуру любого из них, этап 1 не включается до первого тика вместо падения на ходу.
	 */
	static String checkVmpSignatures() {
		try {
			Class<?> staged = Class.forName("com.ishland.vmp.common.playerwatching.NearbyEntityTracking$StagedTracker");
			staged.getDeclaredMethod("tracker");
			staged.getDeclaredMethod("tickAdded");
			Class<?> areaMap = Class.forName("com.ishland.vmp.common.maps.AreaMap");
			areaMap.getMethod("getObjectsInRange", long.class);
			areaMap.getMethod("update", Object.class, int.class, int.class, int.class);
			Class<?> trackerExt = Class.forName("com.ishland.vmp.common.playerwatching.EntityTrackerExtension");
			trackerExt.getMethod("isPositionUpdated");
			trackerExt.getMethod("tryTick");
			trackerExt.getMethod("updatePosition");
			Class<?> playerExt = Class.forName("com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension");
			playerExt.getMethod("vmpTracking$isPositionUpdated");
			playerExt.getMethod("vmpTracking$updatePosition");
			Class<?> tacs = Class.forName("com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage");
			tacs.getMethod("getWorld");
			tacs.getMethod("invokeGetViewDistance", net.minecraft.server.level.ServerPlayer.class);
			Class<?> tacsTracker = Class.forName("com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker");
			tacsTracker.getMethod("getTrackedSection");
			tacsTracker.getMethod("setTrackedSection", net.minecraft.core.SectionPos.class);
			tacsTracker.getMethod("invokeGetMaxTrackDistance");
			Class<?> tacsLm = Class.forName("com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageLevelManager");
			tacsLm.getMethod("getField_17443");
			return "";
		} catch (ReflectiveOperationException | LinkageError e) {
			return "сигнатуры VMP не совпали: " + e;
		}
	}

	/** polymer: сущности с виртуальными «держателями» и {@code PolymerEntity} в режиме {@code full} — на главном потоке. */
	private static void initPolymer(FabricLoader fl) {
		MethodHandles.Lookup l = MethodHandles.publicLookup();
		boolean ve = fl.isModLoaded("polymer-virtual-entity");
		try {
			Class<?> h = Class.forName("eu.pb4.polymer.virtualentity.impl.HolderAttachmentHolder");
			polymerHolders = l.findVirtual(h, "polymerVE$getHolders", MethodType.methodType(Collection.class))
				.asType(MethodType.methodType(Collection.class, Entity.class));
			Class<?> x = Class.forName("eu.pb4.polymer.virtualentity.impl.EntityExt");
			polymerRidden = l.findVirtual(x, "polymerVE$getVirtualRidden",
					MethodType.methodType(Class.forName("it.unimi.dsi.fastutil.ints.IntList")))
				.asType(MethodType.methodType(Collection.class, Entity.class));
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			polymerHolders = polymerRidden = null;
			if (ve) {
				// «держатели» polymer больше не узнаются — их тики пошли бы из рабочих потоков: full не пускается
				polymerOk = false;
				RozbThreads.LOG.warn("Фаза трекера: отражение polymer-virtual-entity не удалось ({}) — его сущности не "
					+ "распознаются как «только главный поток», режим full не пускается", e.toString());
			}
		}
		try {
			polymerEntity = Class.forName("eu.pb4.polymer.core.api.entity.PolymerEntity");
		} catch (ClassNotFoundException | LinkageError e) {
			polymerEntity = null;
		}
	}

	/**
	 * Режим {@code full}: работу этого трекера (тик и пары) делает главный поток после барьера шага. Рамки — в
	 * {@code sendChanges} они тикают общие {@code MapItemSavedData} (и могут грузить их в общий кэш); polymer — тики
	 * виртуальных «держателей» и его хуки не разбирались.
	 */
	/** Отражение polymer разобрано (или polymer нет): {@link #mainOnly} узнаёт его сущности. */
	static boolean polymerOk() {
		return polymerOk;
	}

	static boolean mainOnly(Entity e) {
		if (e instanceof ItemFrame) return true;
		if (polymerEntity != null && polymerEntity.isInstance(e)) return true;
		try {
			if (polymerHolders != null && !((Collection<?>) polymerHolders.invokeExact(e)).isEmpty()) return true;
			if (polymerRidden != null && !((Collection<?>) polymerRidden.invokeExact(e)).isEmpty()) return true;
		} catch (Throwable t) {
			return true;
		}
		return false;
	}

	public static void onServerStopping() {
		TrackerPool p = pool;
		pool = null;
		if (p != null) p.close();
	}

	/** Вход из миксина: один тик фазы трекера мира. Главный поток. */
	public static void tick(TrackerHost host, ChunkMap.DistanceManager dm, Runnable original) {
		// обёртка встала, а аксессоры VMP — нет, или этап не включён: фаза не создаётся, исходный путь VMP
		if (!(host instanceof pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess)) {
			original.run();
			return;
		}
		TrackerPhase ph = host.rozbThreads$phase();
		TrackerStats.State st = STATS.state();
		// фаза создаётся только в рабочем состоянии; после ошибки она нужна, только если уже есть (карантин, проверка)
		if (ph == null && st != TrackerStats.State.ACTIVE) {
			original.run();
			return;
		}
		if (ph == null) {
			ChunkMap cm = ((IThreadedAnvilChunkStorageLevelManager) dm).getField_17443();
			ServerLevel level = ((IThreadedAnvilChunkStorage) cm).getWorld();
			ph = new TrackerPhase(host, level, cm);
			host.rozbThreads$phase(ph);
			PHASES.add(ph);
		}
		releaseQuarantine();
		ph.tick(dm, original);
	}

	/**
	 * {@code /threads tracker check}: проверка инвариантов всех миров прямо сейчас (главный поток). Без сведений, кто
	 * сдвинулся, каждое расхождение с формулой считается нарушением (в том числе отставание VMP у неподвижных пар) —
	 * для сверки на замороженном сценарии ({@code /tick freeze}).
	 */
	public static java.util.List<String> checkNow() {
		java.util.List<String> out = new java.util.ArrayList<>();
		if (PHASES.isEmpty()) {
			out.add("Фаза трекера ещё не шла (этап выключен, VMP нет или тиков не было)");
			return out;
		}
		for (TrackerPhase ph : PHASES) {
			TrackerCheck.Result r = ph.checkNow();
			out.add(ph.level().dimension().identifier().getPath() + ": пар " + r.pairs() + ", расхождений " + r.violations()
				+ (r.violations() > 0 ? " " + r.kinds() + "; примеры: " + r.examples() : "")
				+ (r.vmpGhosts() > 0 ? "; призраков VMP после выпуска из staging " + r.vmpGhosts() : ""));
		}
		return out;
	}

	/** Параллельная фаза разрешена в этом тике. */
	static boolean parallelAllowed() {
		return STATS.state() == TrackerStats.State.ACTIVE && mode != ThreadsConfig.TrackerMode.SEQUENTIAL && pool != null
			&& !pool.dead();
	}

	/** Мерить и проверять фазу (этап включён и прошёл проверки при старте, в любом режиме и после ошибки). */
	static boolean observed() {
		TrackerStats.State s = STATS.state();
		return s == TrackerStats.State.ACTIVE || s == TrackerStats.State.FAILED;
	}

	/** Ошибка или таймаут параллельной части: этап выключается до перезапуска, одна строка в лог (со стеком). */
	static void fail(String what, Throwable error, String thread) {
		boolean first = STATS.state() != TrackerStats.State.FAILED;
		STATS.state(TrackerStats.State.FAILED, what + (error != null ? ": " + error : ""));
		ThreadsState.violations().recordLocal("трекер: " + what);
		// отладочная отправка: сбой этапа — сразу пачка сбоя (повторные отказы — тем же событием со счётчиком)
		DebugReporter.failure(error == null ? "timeout" : "poolException", "фаза трекера: " + what + ", этап 1 выключен", error,
			null, null);
		if (!first) return;
		if (error != null) {
			RozbThreads.LOG.error("Фаза трекера: {} (поток {}) — тик доделан на главном потоке, этап 1 выключен до "
				+ "перезапуска", what, thread, error);
		} else {
			RozbThreads.LOG.error("Фаза трекера: {} — тик доделан на главном потоке, этап 1 выключен до перезапуска", what);
		}
	}

	/**
	 * Шаг чужой работы на общем пуле ({@link #sharedPool}, счёт мобов для спавна) не дошёл до барьера: пул после этого
	 * мёртв, и параллельная фаза трекера до перезапуска идёт исходным путём VMP — этап честно числится выключенным после
	 * ошибки (сводка, панель). ERROR в лог всегда (пул умирает один раз, второго вызова нет): причина, стек ошибки или
	 * стеки пула при таймауте. Если этап уже выключен другой ошибкой, её причина в сводке остаётся.
	 */
	public static void sharedStepFailed(String step, TrackerPool p, TrackerPool.StepResult r) {
		boolean timeout = r.outcome() == TrackerPool.Outcome.TIMEOUT;
		String what = (timeout ? "таймаут барьера" : "ошибка") + " в шаге «" + step + "» на общем пуле";
		if (timeout) {
			RozbThreads.LOG.error("Фаза трекера: {} за {} мс — пул остановлен, этап 1 выключен до перезапуска, «{}» дальше "
				+ "считается прежним путём; стеки пула:\n{}", what, r.waitNanos() / 1_000_000L, step, p.stacks());
		} else {
			RozbThreads.LOG.error("Фаза трекера: {} (поток {}) — пул остановлен, этап 1 выключен до перезапуска, «{}» дальше "
				+ "считается прежним путём", what, r.errorThread(), step, r.error());
		}
		ThreadsState.violations().recordLocal("трекер: " + what);
		DebugReporter.failure(timeout ? "timeout" : "poolException", "общий пул: " + what + ", этап 1 выключен", r.error(),
			timeout ? p.stacks() : null, null);
		if (STATS.state() != TrackerStats.State.FAILED) {
			STATS.state(TrackerStats.State.FAILED, what + (r.error() != null ? ": " + r.error() : ""));
		}
	}

	static void quarantine(ChunkMap.TrackedEntity t, IntPredicate settled, int index) {
		QUARANTINE.put(t, new Quarantined(settled, index));
		STATS.quarantine(QUARANTINE.size());
	}

	static boolean quarantined(ChunkMap.TrackedEntity t) {
		return !QUARANTINE.isEmpty() && QUARANTINE.containsKey(t);
	}

	static boolean anyQuarantined() {
		return !QUARANTINE.isEmpty();
	}

	private static void releaseQuarantine() {
		if (QUARANTINE.isEmpty()) return;
		for (Iterator<Quarantined> it = QUARANTINE.values().iterator(); it.hasNext(); ) {
			Quarantined q = it.next();
			if (q.settled().test(q.index())) it.remove();
		}
		STATS.quarantine(QUARANTINE.size());
		if (QUARANTINE.isEmpty()) RozbThreads.LOG.warn("Фаза трекера: зависший рабочий поток отпустил трекеры, дальше — "
			+ "исходный путь VMP");
	}
}
