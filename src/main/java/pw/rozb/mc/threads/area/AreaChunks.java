package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsProps;
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.TickStats;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Тик чанков по областям (этап 2.2; «Лимит мобов»): естественный спавн и случайные тики. Ванильный
 * {@code tickChunks} идёт как шёл — со всеми вставками ServerCore, Carpet и VMP, — но вызовы «тикнуть чанк спавна» и
 * «тикнуть чанк блоков» главный поток не исполняет, а записывает; перед особыми спавнерами записанное раскладывается
 * по областям и исполняется пулом теми же ванильными методами.
 *
 * <p>Состояния спавна областей хранит {@link AreaChunkSpawnState}, подсчёт мобов — {@link AreaMobCounts}.
 */
public final class AreaChunks {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int REPORT_PERIOD = 1200;

	private AreaChunks() {
	}

	/** Включить или выключить общий ванильный лимит мобов мира ({@code globalMobCap}). */
	public static void configure(boolean globalCap) {
		AreaChunkSpawnState.configure(globalCap);
	}

	/**
	 * Раскладки без лишней работы (ключ {@code "fastLayouts": true}, поле
	 * {@link pw.rozb.mc.threads.ThreadsConfig#fastLayouts()}, или свойство JVM {@code -Drozb.threads.area.fastLayouts=true};
	 * по умолчанию включено): раскладка чанков по областям берётся прошлая, если записаны те же чанки в том же порядке
	 * ({@link AreaLayout}), включая порядок раздачи областей.
	 */
	static final boolean FAST_LAYOUTS = configKey(pw.rozb.mc.threads.ThreadsConfig::fastLayouts)
		|| ThreadsProps.flag(ThreadsProps.AREA_FAST_LAYOUTS);
	/** Самопроверка: каждый тик, когда раскладка взята прошлая, сверить её с полной пересборкой; расхождение — ERROR. */
	private static final boolean LAYOUT_CHECK = ThreadsProps.flag(ThreadsProps.AREA_LAYOUT_CHECK);

	static boolean configKey(java.util.function.Predicate<pw.rozb.mc.threads.ThreadsConfig> key) {
		try {
			pw.rozb.mc.threads.ThreadsConfig c = pw.rozb.mc.threads.EarlyConfig.loaded();
			if (c == null) {
				c = pw.rozb.mc.threads.EarlyConfig.load(
					net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("rozb_threads/config.json"));
			}
			return key.test(c);
		} catch (Exception | LinkageError e) {
			return false;
		}
	}

	/**
	 * Отсечение заведомо пустых проверок спавна ({@link AreaSpawnSkip}): ключ {@code "spawnCapSkip": true} (поле
	 * {@link pw.rozb.mc.threads.ThreadsConfig#spawnCapSkip()}) или свойство JVM {@code -Drozb.threads.area.spawnCapSkip=true};
	 * по умолчанию выключено.
	 */
	static final boolean SPAWN_SKIP = configKey(pw.rozb.mc.threads.ThreadsConfig::spawnCapSkip)
		|| ThreadsProps.flag(ThreadsProps.AREA_SPAWN_CAP_SKIP);

	/** Прошлая раскладка чанков мира ({@link #FAST_LAYOUTS}). Главный поток. */
	private static final Map<ServerLevel, AreaLayout<LevelChunk>> LAYOUTS = new WeakHashMap<>();
	private static long layoutBuilds, layoutChecks, layoutMismatches;
	private static boolean layoutLogged;

	// запись одного tickChunks: главный поток, миры идут по очереди
	private static boolean collecting;
	private static Thread collector;
	private static final ArrayList<LevelChunk> spawnChunks = new ArrayList<>(), tickChunks = new ArrayList<>();
	private static long timeDiff;
	private static int tickSpeed;
	private static NaturalSpawner.SpawnState passed;

	private static long ticks, spawnSum, tickSum, barrierSum;
	private static final AreaWorkStats WORK = new AreaWorkStats();

	/** Освободить кэши выгружаемого мира. Главный поток. */
	public static void forget(ServerLevel level) {
		if (level == null) return;
		AreaChunkSpawnState.forget(level);
		LAYOUTS.remove(level);
		AreaMobCounts.forget(level);
	}

	/** Освободить кэши и буферы фазы чанков при остановке сервера (явный lifecycle). */
	static void reset() {
		AreaChunkSpawnState.resetAll();
		LAYOUTS.clear();
		AreaMobCounts.reset();
		spawnChunks.clear();
		tickChunks.clear();
		passed = null;
		collecting = false;
		collector = null;
	}

	/** Начало {@code tickChunks} мира: дальше вызовы тика чанков записываются. */
	public static void begin() {
		if (!AreaGate.entities() || AreaEntities.dead()) {
			// раскладки держат объекты чанков — без этапа не нужны
			if (!LAYOUTS.isEmpty()) LAYOUTS.clear();
			return;
		}
		collecting = true;
		collector = Thread.currentThread();
		spawnChunks.clear();
		tickChunks.clear();
		passed = null;
	}

	/**
	 * Прошедшее время записанного {@code tickSpawningChunk} (на 26.2 он его берёт и прибавляет ко времени обитания
	 * чанка; на 26.3 параметра нет, время всегда 1). Пишет главный поток до фазы, читают потоки областей того же мира.
	 */
	static long spawnTimeDiff() {
		return timeDiff;
	}

	/** Вызов {@code tickSpawningChunk} главным потоком: записать вместо исполнения. */
	public static boolean collectSpawn(LevelChunk chunk, long diff, NaturalSpawner.SpawnState state) {
		if (!collecting || Thread.currentThread() != collector) return false;
		spawnChunks.add(chunk);
		timeDiff = diff;
		passed = state;
		return true;
	}

	/** Вызов {@code ServerLevel.tickChunk} главным потоком: записать вместо исполнения. */
	public static boolean collectTick(LevelChunk chunk, int speed) {
		if (!collecting || Thread.currentThread() != collector) return false;
		tickChunks.add(chunk);
		tickSpeed = speed;
		return true;
	}

	/** Вызов ванильного {@code createState} с подменёнными списком сущностей и запросом чанка. */
	@FunctionalInterface
	public interface Create {
		NaturalSpawner.SpawnState call(Iterable<Entity> entities, NaturalSpawner.ChunkGetter getter, LocalMobCapCalculator mobCaps);
	}

	public static Iterable<Entity> createStateEntities(Iterable<Entity> entities) {
		return AreaMobCounts.createStateEntities(entities);
	}

	public static NaturalSpawner.SpawnState create(ServerLevel level, int spawnableChunkCount, Iterable<Entity> entities,
			NaturalSpawner.ChunkGetter getter, LocalMobCapCalculator mobCaps, Create original) {
		return AreaMobCounts.create(level, spawnableChunkCount, entities, getter, mobCaps, original);
	}

	static String sumMismatch(Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> byArea, Object2IntOpenHashMap<MobCategory> total) {
		return AreaMobCounts.sumMismatch(byArea, total);
	}

	public static void recount(ServerLevel level, NaturalSpawner.SpawnState global, Iterable<Entity> entities) {
		AreaMobCounts.recount(level, global, entities);
	}

	/** Записанное исполняется по областям. Главный поток; зовётся перед особыми спавнерами и в конце {@code tickChunks}. */
	public static void run(ServerChunkCache cache, boolean spawnEnemies) {
		if (!collecting) return;
		collecting = false;
		ServerLevel level = (ServerLevel) cache.getLevel();
		if (spawnChunks.isEmpty() && tickChunks.isEmpty()) {
			// мир без тикающих чанков: прошлая раскладка держала бы выгруженные чанки
			LAYOUTS.remove(level);
			return;
		}
		int size = AreaRuntime.areaSize();
		AreaLayout<LevelChunk> layout = layout(level, size);
		int areaCount = layout.areaCount();
		AreaChunkSpawnState.ensureAreaArrays(areaCount);
		NaturalSpawner.SpawnState[] states = AreaChunkSpawnState.states();
		List<MobCategory>[] cats = AreaChunkSpawnState.cats();
		Arrays.fill(states, 0, areaCount, null);
		Arrays.fill(cats, 0, areaCount, List.of());
		NaturalSpawner.SpawnState global = passed;
		boolean doSpawn = global != null && level.getGameRules().get(GameRules.SPAWN_MOBS);
		// фаза в один поток (счётчики Carpet): решается до отбора, от неё зависит и отсечение спавна
		boolean serial = AreaSerial.now();
		// при области < 8 чанков две параллельные области могут быть в радиусе 128 блоков от одного игрока (общий MobCounts)
		if (doSpawn && size < 8) serial = true;
		boolean skip = false;
		boolean trackGlobalCap = false;
		AreaChunkSpawnState.LevelSpawn activeSpawn = null;
		List<MobCategory> globalCats = List.of();
		int[] beforeGlobal = AreaChunkSpawnState.beforeGlobal();
		if (doSpawn) {
			AreaChunkSpawnState.LevelSpawn ls = AreaChunkSpawnState.get(level);
			// состояние пришло не через пересчёт (кэш этапа 0 выключен чужим модом или первый тик): области без счётчиков
			if (ls == null || ls.global != global) {
				ls = AreaChunkSpawnState.getOrCreate(level);
				ls.reset(global, new Long2ObjectOpenHashMap<>());
			}
			activeSpawn = ls;
			boolean spawnPersistent = level.getGameTime() % 400L == 0L;
			if (AreaChunkSpawnState.globalMobCap() && !PerPlayerSpawnsBridge.active()) {
				List<MobCategory> base = NaturalSpawner.getFilteredSpawningCategories(global, spawnEnemies, spawnPersistent);
				globalCats = AreaGlobalCap.filter(base, Enum::ordinal, c -> global.getMobCategoryCounts().getInt(c),
					ls.globalAdded, MobCategory::getMaxInstancesPerChunk, global.getSpawnableChunkCount());
				trackGlobalCap = !globalCats.isEmpty();
				if (trackGlobalCap) Arrays.fill(beforeGlobal, 0);
				for (int k = 0; k < areaCount; k++) {
					if (layout.spawnCount(k) == 0) continue;
					NaturalSpawner.SpawnState st = ls.state(layout.area(k), cache);
					states[k] = st;
					cats[k] = globalCats;
					if (trackGlobalCap) {
						var areaCounts = st.getMobCategoryCounts();
						for (int i = 0, cn = globalCats.size(); i < cn; i++) {
							MobCategory cat = globalCats.get(i);
							beforeGlobal[cat.ordinal()] += areaCounts.getInt(cat);
						}
					}
				}
			} else {
				for (int k = 0; k < areaCount; k++) {
					if (layout.spawnCount(k) == 0) continue;
					NaturalSpawner.SpawnState st = ls.state(layout.area(k), cache);
					states[k] = st;
					// отбор категорий — главным потоком: в нём стоят вставки ServerCore
					cats[k] = NaturalSpawner.getFilteredSpawningCategories(st, spawnEnemies, spawnPersistent);
				}
			}
			// лимит на игрока: строки игроков заводит главный поток, в фазе карта только читается
			Map<ServerPlayer, LocalMobCapCalculator.MobCounts> perPlayer = global.localMobCapCalculator.playerMobCounts;
			for (ServerPlayer p : level.players()) perPlayer.computeIfAbsent(p, k -> new LocalMobCapCalculator.MobCounts());
			skip = SPAWN_SKIP && AreaSpawnSkip.usable(global, size, serial);
			// снимки для попытки спавна: раскладка игроков, пределы категорий и плоский снимок для AreaSpawnSkip
			AreaSpawn.begin(level, perPlayer, skip);
		}
		int speed = tickSpeed;
		NaturalSpawner.SpawnState fallback = global;
		AreaPhase phase = AreaRuntime.phase();
		phase.serial(serial);
		boolean skipHere = skip;
		// вес области — чанки спавна (попытка спавна дороже случайных тиков) и чанки блоков
		long[] order = layout.heavyFirst();
		boolean debug = DebugReporter.on();
		String dim = debug ? level.dimension().identifier().toString() : null;
		if (debug) DebugReporter.phaseDim(dim);
		AreaPhase.Result r = phase.run(order, a -> {
			int k = layout.indexOf(a);
			spawnArea(cache, layout, k, states[k], cats[k], fallback, a, size, skipHere);
			for (int i = layout.tickStart(k), end = layout.tickEnd(k); i < end; i++) {
				level.tickChunk(layout.tickAt(i), speed);
				// встряска (стенд): пауза между чанками области
				if (AreaShake.GLOBAL != null) AreaShake.GLOBAL.pause();
			}
		}, AreaRuntime::pump, AreaEntities.timeoutNanos());
		AreaSpawn.end();
		if (trackGlobalCap && activeSpawn != null) {
			for (int i = 0, cn = globalCats.size(); i < cn; i++) {
				MobCategory cat = globalCats.get(i);
				int ord = cat.ordinal();
				int after = 0;
				for (int k = 0; k < areaCount; k++) {
					if (states[k] != null && layout.spawnCount(k) > 0) after += states[k].getMobCategoryCounts().getInt(cat);
				}
				int delta = after - beforeGlobal[ord];
				if (delta > 0) activeSpawn.globalAdded[ord] += delta;
			}
		}
		if (r.workersStopped()) {
			Arrays.fill(states, 0, areaCount, null);
			Arrays.fill(cats, 0, areaCount, null);
		} else {
			AreaChunkSpawnState.resetAreaArraysOnTimeout();
		}
		if (debug) {
			DebugReporter.phase(TickStats.Phase.CHUNKS, r.nanos());
			DebugReporter.hot(dim, r.maxArea(), r.maxAreaNanos());
		}
		// барьер — и при сбое фазы: отложенное должно попасть в сохранение (после таймаута — только то, что мир не пишет)
		barrierSum += AreaEntities.barrier(r, "тик чанков по областям");
		if (r.outcome() != AreaPhase.Outcome.DONE) AreaEntities.failed("тик чанков по областям", r);
		// strict: инварианты на барьере фазы чанков
		AreaInvariants.afterChunks(level, order);
		ticks++;
		WORK.record(r);
		spawnSum += spawnChunks.size();
		tickSum += tickChunks.size();
		spawnChunks.clear();
		tickChunks.clear();
		if (ticks >= REPORT_PERIOD) report();
	}

	/** Чанки спавна области: ванильный вызов на каждый, с отсечением пустых проверок ({@link AreaSpawnSkip}) или без. */
	private static void spawnArea(ServerChunkCache cache, AreaLayout<LevelChunk> layout, int k,
			NaturalSpawner.SpawnState areaState, List<MobCategory> categories, NaturalSpawner.SpawnState fallback,
			long area, int size, boolean skip) {
		int from = layout.spawnStart(k), to = layout.spawnEnd(k);
		if (from >= to) return;
		NaturalSpawner.SpawnState state = areaState != null ? areaState : fallback;
		if (skip) {
			AreaSpawnSkip.spawn(cache, layout, from, to, categories, state, area, size);
			return;
		}
		for (int i = from; i < to; i++) {
			//#if MC>=26.3
			cache.tickSpawningChunk(layout.spawnAt(i), categories, state);
			//#else
			//$ cache.tickSpawningChunk(layout.spawnAt(i), timeDiff, categories, state);
			//#endif
			if (AreaShake.GLOBAL != null) AreaShake.GLOBAL.pause();
		}
	}

	/**
	 * Раскладка чанков этого тика: прошлая, если записано то же ({@link #FAST_LAYOUTS}), иначе полная. Главный поток.
	 */
	private static AreaLayout<LevelChunk> layout(ServerLevel level, int size) {
		if (!FAST_LAYOUTS) return build(size);
		AreaLayout<LevelChunk> last = LAYOUTS.get(level);
		if (last != null && last.sameInput(spawnChunks, tickChunks, size)) {
			if (!LAYOUT_CHECK) return last;
			AreaLayout<LevelChunk> full = build(size);
			layoutChecks++;
			String bad = last.diff(full);
			if (bad == null) {
				if (layoutChecks % 6000 == 1) ThreadsLog.detail(LOG, "Раскладка чанков: сверка {} с полной пересборкой — совпало ({} областей)",
					layoutChecks, full.areaCount());
				return last;
			}
			layoutMismatches++;
			LOG.error("Раскладка чанков: прошлая не совпала с полной пересборкой ({}), беру полную; расхождений {}", bad, layoutMismatches);
			LAYOUTS.put(level, full);
			return full;
		}
		AreaLayout<LevelChunk> fresh = build(size);
		LAYOUTS.put(level, fresh);
		layoutBuilds++;
		if (!layoutLogged) {
			layoutLogged = true;
			ThreadsLog.detail(LOG, "Раскладка чанков по областям пересобирается, только когда записанные чанки сменились (fastLayouts){}",
				LAYOUT_CHECK ? "; самопроверка включена" : "");
		}
		return fresh;
	}

	private static AreaLayout<LevelChunk> build(int size) {
		return AreaLayout.build(spawnChunks, tickChunks, size, c -> {
			ChunkPos p = c.getPos();
			return AreaGrid.ofChunk(p.x(), p.z(), size);
		});
	}

	private static void report() {
		String line = org.slf4j.helpers.MessageFormatter.arrayFormat("Тик чанков по областям за {} тиков миров: чанков спавна на тик {}, чанков блоков {}; областей {}, одновременно "
				+ "до {}; фаза {} мс в среднем, худшая {} мс; записей барьера {}; точек безопасности {}; в тиках с областями ({}): фаза {} мс, работа "
				+ "потоков {} мс, самая долгая область {} мс",
			new Object[] {ticks, avg(spawnSum), avg(tickSum), avg(WORK.areas), avg(WORK.parallel), String.format("%.2f", WORK.nanos / 1e6 / ticks),
			String.format("%.2f", WORK.peakNanos / 1e6), avg(barrierSum), WORK.safepoints, WORK.runs, WORK.perRun(WORK.nanos), WORK.perRun(WORK.workerNanos), WORK.perRun(WORK.longestNanos)}).getMessage();
		line += "; " + AreaSpawn.report(ticks);
		if (SPAWN_SKIP) line += "; " + AreaSpawnSkip.report(ticks);
		if (FAST_LAYOUTS) line += String.format("; раскладка чанков: пересборок %.2f на тик", (double) layoutBuilds / Math.max(1, ticks));
		ThreadsLog.detail(LOG, line);
		AreaGate.chunksLine(line);
		ticks = spawnSum = tickSum = barrierSum = 0;
		WORK.reset();
		layoutBuilds = 0;
	}

	private static String avg(long sum) {
		return String.format("%.1f", (double) sum / Math.max(1, ticks));
	}
}
