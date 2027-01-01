package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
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
import pw.rozb.mc.threads.tracker.TrackerRuntime;
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.TickStats;
import pw.rozb.mc.threads.mixin.area.AreaLocalMobCapAccess;
import pw.rozb.mc.threads.mixin.area.AreaMobCountsAccess;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * Тик чанков по областям (этап 2.2; , «Лимит мобов»): естественный спавн и случайные тики. Ванильный
 * {@code tickChunks} идёт как шёл — со всеми вставками ServerCore, Carpet и VMP, — но вызовы «тикнуть чанк спавна» и
 * «тикнуть чанк блоков» главный поток не исполняет, а записывает; перед особыми спавнерами записанное раскладывается
 * по областям и исполняется пулом теми же ванильными методами.
 *
 * <p>Лимит мобов — на область : у области своё состояние спавна со счётчиком категорий по её мобам, а
 * предел — ванильный предел мира целиком. Общего лимита мира как отдельного ограничения нет; лимит на игрока общий
 * (при области 8 игрок не бывает рядом с двумя областями, которые тикают одновременно). Счётчики областей
 * пересчитываются вместе с ванильным состоянием спавна (то есть с периодом кэша этапа 0), между пересчётами растут от
 * собственного спавна области.
 */
public final class AreaChunks {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int REPORT_PERIOD = 1200;
	private static volatile boolean globalMobCap = ThreadsProps.flag(ThreadsProps.AREA_GLOBAL_MOB_CAP);
	private static final int[] beforeGlobal = new int[MobCategory.values().length];

	private AreaChunks() {
	}

	/** Включить или выключить общий ванильный лимит мобов мира ({@code globalMobCap}). */
	public static void configure(boolean globalCap) {
		globalMobCap = globalCap || ThreadsProps.flag(ThreadsProps.AREA_GLOBAL_MOB_CAP);
	}

	/** Состояния спавна областей одного мира. Меняет только главный поток вне фазы; поток области берёт своё. */
	private static final class LevelSpawn {
		NaturalSpawner.SpawnState global;
		Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts = new Long2ObjectOpenHashMap<>();
		final Long2ObjectOpenHashMap<NaturalSpawner.SpawnState> states = new Long2ObjectOpenHashMap<>();
		final int[] globalAdded = new int[MobCategory.values().length];

		void reset(NaturalSpawner.SpawnState global, Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts) {
			this.global = global;
			this.counts = counts;
			this.states.clear();
			java.util.Arrays.fill(this.globalAdded, 0);
		}

		NaturalSpawner.SpawnState state(long area, ServerChunkCache cache) {
			NaturalSpawner.SpawnState s = states.get(area);
			if (s == null) {
				Object2IntOpenHashMap<MobCategory> c = counts.get(area);
				s = new NaturalSpawner.SpawnState(global.getSpawnableChunkCount(), c != null ? c : new Object2IntOpenHashMap<>(),
					new AreaPotential(global.spawnPotential), global.localMobCapCalculator);
				PerPlayerSpawnsBridge.attach(cache, global, s);
				states.put(area, s);
			}
			return s;
		}
	}

	// переиспользуемые массивы состояния областей на время run() — без Long2ObjectLinkedOpenHashMap и без Bucket
	private static NaturalSpawner.SpawnState[] areaStates = new NaturalSpawner.SpawnState[256];
	@SuppressWarnings("unchecked")
	private static List<MobCategory>[] areaCats = new List[256];

	@SuppressWarnings("unchecked")
	private static void ensureAreaArrays(int n) {
		if (areaStates.length < n) {
			int nc = Math.max(n, areaStates.length * 2);
			areaStates = new NaturalSpawner.SpawnState[nc];
			areaCats = new List[nc];
		}
	}

	private static final Map<ServerLevel, LevelSpawn> SPAWN = new WeakHashMap<>();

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

	/** Переиспользуемый кэш поиска чанков для {@link Counting} на главном потоке; очищается в {@code finally} и {@link #reset}. */
	private static final ChunkLookupCache<LevelChunk> COUNTING_CACHE = new ChunkLookupCache<>();

	/** Освободить кэши выгружаемого мира. Главный поток. */
	public static void forget(ServerLevel level) {
		if (level == null) return;
		SPAWN.remove(level);
		LAYOUTS.remove(level);
		PASSES.remove(level);
	}

	/** Освободить кэши и буферы фазы чанков при остановке сервера (явный lifecycle). */
	static void reset() {
		SPAWN.clear();
		LAYOUTS.clear();
		PASSES.clear();
		COUNTING_CACHE.clear();
		spawnChunks.clear();
		tickChunks.clear();
		java.util.Arrays.fill(areaStates, null);
		java.util.Arrays.fill(areaCats, null);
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

	/**
	 * Счёт мобов по областям внутри самого ванильного {@code createState}, без второго обхода сущностей. Ванильный
	 * цикл берёт сущность из списка и тут же, синхронно, спрашивает её чанк; найденный чанк — ровно тот случай, когда
	 * ваниль прибавляет единицу к счётчику категории. Обёртка списка помнит текущую сущность, обёртка запроса чанка
	 * прибавляет её категорию области этого чанка. Только главный поток.
	 */
	private static final class Counting implements Iterable<Entity>, NaturalSpawner.ChunkGetter, Consumer<LevelChunk> {
		/** Список, который обходит ваниль; в 26.3 его подставляет {@link #createStateEntities} в момент обхода. */
		Iterable<Entity> entities;
		final NaturalSpawner.ChunkGetter getter;
		final int size;
		final Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts = new Long2ObjectOpenHashMap<>();
		final Object2IntOpenHashMap<MobCategory> total = new Object2IntOpenHashMap<>();
		final ChunkLookupCache<LevelChunk> cache;
		Entity current;
		Consumer<LevelChunk> out;
		long lastArea;
		Object2IntOpenHashMap<MobCategory> lastCounts;
		LevelChunk found;

		Counting(Iterable<Entity> entities, NaturalSpawner.ChunkGetter getter, int size, ChunkLookupCache<LevelChunk> cache) {
			this.entities = entities;
			this.getter = getter;
			this.size = size;
			this.cache = cache;
		}

		@Override
		public Iterator<Entity> iterator() {
			Iterator<Entity> it = entities.iterator();
			return new Iterator<>() {
				@Override
				public boolean hasNext() {
					return it.hasNext();
				}

				@Override
				public Entity next() {
					return current = it.next();
				}
			};
		}

		@Override
		public void query(long chunkKey, Consumer<LevelChunk> output) {
			int slot = ChunkLookupCache.slot(chunkKey);
			byte st = cache.probeAt(slot, chunkKey);
			if (st != ChunkLookupCache.EMPTY) {
				if (st == ChunkLookupCache.HIT) {
					LevelChunk c = cache.valueAt(slot);
					output.accept(c);
					count(c);
				}
				return;
			}
			Consumer<LevelChunk> outer = out;
			out = output;
			found = null;
			try {
				getter.query(chunkKey, this);
			} finally {
				out = outer;
			}
			// кэшируем только при нормальном завершении запроса, не при исключении из getter.query
			cache.putAt(slot, chunkKey, found);
		}

		@Override
		public void accept(LevelChunk chunk) {
			found = chunk;
			out.accept(chunk);
			count(chunk);
		}

		private void count(LevelChunk chunk) {
			Entity e = current;
			if (e == null) return;
			MobCategory category = e.getType().getCategory();
			ChunkPos p = chunk.getPos();
			long area = AreaGrid.ofChunk(p.x(), p.z(), size);
			Object2IntOpenHashMap<MobCategory> c = lastCounts;
			if (c == null || area != lastArea) {
				c = counts.get(area);
				if (c == null) counts.put(area, c = new Object2IntOpenHashMap<>());
				lastArea = area;
				lastCounts = c;
			}
			c.addTo(category, 1);
			total.addTo(category, 1);
		}

		/** Сумма по областям сошлась с ванильными счётчиками мира: обёртки сработали так, как рассчитано. */
		boolean matches(NaturalSpawner.SpawnState state) {
			var vanilla = state.getMobCategoryCounts();
			for (MobCategory category : MobCategory.values()) {
				if (total.getInt(category) != vanilla.getInt(category)) return false;
			}
			return true;
		}
	}

	/** Обёртка счёта на время ванильного {@code createState} ({@link #create}); вне его — {@code null}. Главный поток. */
	private static Counting counting;
	/** Класс списка, который ваниль обходила в прошлый раз (сырой список мира или фильтр C2ME). Главный поток. */
	private static Class<?> seenEntities;

	/**
	 * 26.3: список сущностей, который обходит {@code createState} (его берёт сам ванильный метод). Запоминает класс
	 * списка для параллельного счёта; внутри {@link #create} отдаёт вместо него обёртку счёта по областям.
	 */
	public static Iterable<Entity> createStateEntities(Iterable<Entity> entities) {
		seenEntities = entities.getClass();
		Counting c = counting;
		if (c == null) return entities;
		c.entities = entities;
		return c;
	}

	/** Сколько раз подряд счёт внутри {@code createState} не сошёлся; после {@link #FAST_GIVE_UP} — только второй обход. */
	private static int fastMismatches;
	private static final int FAST_GIVE_UP = 3;
	private static final boolean CHECK_FAST = ThreadsProps.flag(ThreadsProps.CHECK_MOB_COUNT);

	/**
	 * Сверять параллельный счёт мобов с ванильным при каждом пересчёте: свойство стенда или {@code strict} (инвариант
	 * «счётчики сходятся с пересчётом»). Сверка {@link #checkFast} со вторым обходом в инвариант не идёт: второй обход
	 * берёт все загруженные чанки, ванильный счёт — только те, что отдаёт запрос чанка {@code createState}, и на 26.3
	 * они расходятся без всякой гонки.
	 */
	private static boolean checkCounts() {
		return CHECK_FAST || AreaInvariants.on();
	}
	private static long fastChecks;

	/**
	 * Пересчёт ванильного состояния спавна мира вместе со счётчиками категорий по областям. Обычно — за один обход
	 * ({@link Counting}); если чужой мод переписал цикл {@code createState} и сумма по областям не сошлась с
	 * ванильными счётчиками, — прежним вторым обходом ({@link #recount}).
	 */
	public static NaturalSpawner.SpawnState create(ServerLevel level, int spawnableChunkCount, Iterable<Entity> entities,
			NaturalSpawner.ChunkGetter getter, LocalMobCapCalculator mobCaps, Create original) {
		if (!AreaGate.entities() || AreaEntities.dead()) return original.call(entities, getter, mobCaps);
		//#if MC<26.3
		//$ // 26.2: ваниль обходит переданный список (сырой список мира или фильтр C2ME) — класс известен сразу
		//$ seenEntities = entities.getClass();
		//#endif
		if (fastMismatches >= FAST_GIVE_UP) {
			NaturalSpawner.SpawnState s = original.call(entities, getter, mobCaps);
			recount(level, s, entities);
			return s;
		}
		if (PARALLEL && !parallelOff) {
			NaturalSpawner.SpawnState s = parallel(level, spawnableChunkCount, entities, getter, mobCaps, original);
			if (s != null) return s;
		}
		Counting c = new Counting(entities, getter, AreaRuntime.areaSize(), COUNTING_CACHE);
		NaturalSpawner.SpawnState s;
		counting = c;
		try {
			s = original.call(c, c, mobCaps);
		} finally {
			counting = null;
			COUNTING_CACHE.clear();
		}
		if (!c.matches(s)) {
			fastMismatches++;
			LOG.warn("Счёт мобов по областям внутри createState не сошёлся с ванильным ({} против {}), раз {} из {}: "
				+ "считаю вторым обходом{}", c.total, s.getMobCategoryCounts(), fastMismatches, FAST_GIVE_UP,
				fastMismatches >= FAST_GIVE_UP ? "; дальше только им" : "");
			recount(level, s, entities);
			return s;
		}
		fastMismatches = 0;
		LevelSpawn ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
		ls.reset(s, c.counts);
		if (CHECK_FAST) checkFast(level, s, entities, c.counts);
		return s;
	}

	/** Счёт на потоках пула ({@link MobCountPass}); выключается ключом {@code -Drozb.threads.parallelMobCount=false}. */
	private static final boolean PARALLEL = ThreadsProps.flagDefaultTrue(ThreadsProps.PARALLEL_MOB_COUNT);
	/** Раз во столько пересчётов параллельный счёт сверяется с ванильным обходом и на живом. */
	private static final int PARALLEL_CHECK_EVERY = 1024;
	private static final Map<ServerLevel, MobCountPass> PASSES = new WeakHashMap<>();
	private static boolean parallelOff;
	private static long parallelRuns;

	/**
	 * Пересчёт на потоках пула. {@code null} — посчитать не вышло (нет пула, незнакомая обёртка списка, сбой шага):
	 * вызывающий считает прежним путём; {@code mobCaps} в этом случае не тронут. Сверка с ванильным обходом — каждый
	 * раз под ключом стенда и раз в {@link #PARALLEL_CHECK_EVERY} пересчётов всегда; расхождение — ERROR, параллельный
	 * счёт выключается до перезапуска, в дело идёт ванильный результат.
	 */
	private static NaturalSpawner.SpawnState parallel(ServerLevel level, int spawnableChunkCount, Iterable<Entity> entities,
			NaturalSpawner.ChunkGetter getter, LocalMobCapCalculator mobCaps, Create original) {
		MobCountPass.Result r;
		try {
			// какой список обходит ваниль, узнаём на её обходе (Counting или сверка); до первого — прежним путём
			if (seenEntities == null || TrackerRuntime.sharedPool() == null) return null;
			r = PASSES.computeIfAbsent(level, l -> new MobCountPass()).run(level, spawnableChunkCount, seenEntities, getter, mobCaps,
				AreaRuntime.areaSize());
		} catch (RuntimeException e) {
			PASSES.remove(level);
			LOG.error("Параллельный счёт мобов упал, выключаю до перезапуска", e);
			parallelOff = true;
			// счётчики по игрокам могли быть заполнены частично: ванильный обход берёт свежие
			NaturalSpawner.SpawnState v = original.call(entities, getter, new LocalMobCapCalculator(level.getChunkSource().chunkMap));
			recount(level, v, entities);
			return v;
		}
		if (r == null) {
			if (TrackerRuntime.sharedPool() == null) PASSES.remove(level);
			return null;
		}
		long run = parallelRuns++;
		if (checkCounts() || run % PARALLEL_CHECK_EVERY == 0) {
			LocalMobCapCalculator fresh = new LocalMobCapCalculator(level.getChunkSource().chunkMap);
			NaturalSpawner.SpawnState v = original.call(entities, getter, fresh);
			String bad = mismatch(r, v, mobCaps, fresh);
			if (bad != null) {
				LOG.error("Параллельный счёт мобов не сошёлся с ванильным ({}), выключаю до перезапуска", bad);
				parallelOff = true;
				recount(level, v, entities);
				AreaInvariants.mobCounts(level, "параллельный счёт мобов не сошёлся с ванильным", bad);
				return v;
			}
			// счётчики областей в сумме — те же, что у мира (их пишут потоки пула по ячейкам)
			String sum = sumMismatch(r.counts(), r.total());
			if (sum != null) AreaInvariants.mobCounts(level, "сумма счётчиков мобов по областям не равна счётчикам мира", sum);
			if (run % 6000 == 0) ThreadsLog.detail(LOG, "Параллельный счёт мобов: сверка с ванильным на пересчёте {} — совпало ({})", run + 1, r.total());
		}
		LevelSpawn ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
		ls.reset(r.state(), r.counts());
		if (CHECK_FAST) checkFast(level, r.state(), entities, r.counts());
		return r.state();
	}

	/** Сумма счётчиков категорий по областям против счётчиков мира: {@code null} — сошлось, иначе что разошлось. */
	static String sumMismatch(Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> byArea, Object2IntOpenHashMap<MobCategory> total) {
		Object2IntOpenHashMap<MobCategory> sum = new Object2IntOpenHashMap<>();
		for (Object2IntOpenHashMap<MobCategory> c : byArea.values()) {
			for (var e : c.object2IntEntrySet()) sum.addTo(e.getKey(), e.getIntValue());
		}
		for (MobCategory category : MobCategory.values()) {
			if (sum.getInt(category) != total.getInt(category)) return "по областям " + sum + ", у мира " + total;
		}
		return null;
	}

	private static String mismatch(MobCountPass.Result r, NaturalSpawner.SpawnState vanilla, LocalMobCapCalculator ours,
			LocalMobCapCalculator theirs) {
		var counts = vanilla.getMobCategoryCounts();
		for (MobCategory category : MobCategory.values()) {
			if (r.total().getInt(category) != counts.getInt(category)) return "категории: " + r.total() + " против " + counts;
		}
		Map<ServerPlayer, Object> a = ((AreaLocalMobCapAccess) ours).rozbThreads$playerMobCounts();
		Map<ServerPlayer, Object> b = ((AreaLocalMobCapAccess) theirs).rozbThreads$playerMobCounts();
		if (a.size() != b.size()) return "игроков со счётчиками: " + a.size() + " против " + b.size();
		for (Map.Entry<ServerPlayer, Object> e : a.entrySet()) {
			Object other = b.get(e.getKey());
			if (other == null || !((AreaMobCountsAccess) e.getValue()).rozbThreads$counts()
				.equals(((AreaMobCountsAccess) other).rozbThreads$counts())) {
				return "счётчики игрока " + e.getKey().getScoreboardName();
			}
		}
		return null;
	}

	/** Сверка со вторым обходом (стенд, {@code -Drozb.threads.checkMobCount=true}); при расхождении — ERROR в лог. */
	private static void checkFast(ServerLevel level, NaturalSpawner.SpawnState global, Iterable<Entity> entities,
			Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> fast) {
		LevelSpawn ls = SPAWN.get(level);
		recount(level, global, entities);
		Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> slow = ls.counts;
		ls.counts = fast;
		fastChecks++;
		if (!fast.equals(slow)) {
			LOG.error("Счёт мобов по областям: за один обход {} областей, вторым обходом {}; различия: {}", fast.size(),
				slow.size(), diff(fast, slow));
			AreaInvariants.mobCounts(level, "счёт мобов по областям не сошёлся со вторым обходом", diff(fast, slow));
		} else if (fastChecks % 6000 == 1) {
			ThreadsLog.detail(LOG, "Счёт мобов по областям: сверка {} — совпало ({} областей)", fastChecks, fast.size());
		}
	}

	private static String diff(Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> a,
			Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> b) {
		StringBuilder sb = new StringBuilder();
		int shown = 0;
		for (long k : a.keySet()) {
			if (!a.get(k).equals(b.get(k)) && shown++ < 5) sb.append(AreaGrid.text(k)).append(' ').append(a.get(k)).append(" / ").append(b.get(k)).append("; ");
		}
		for (long k : b.keySet()) {
			if (!a.containsKey(k) && shown++ < 5) sb.append(AreaGrid.text(k)).append(" нет / ").append(b.get(k)).append("; ");
		}
		return sb.toString();
	}

	/**
	 * Счётчики категорий по областям отдельным обходом сущностей — запасной путь {@link #create} и сверка. Те же
	 * сущности и тот же отбор, что у ванильного {@code createState} (без мобов с вечным хранением, только в
	 * загруженных чанках).
	 */
	public static void recount(ServerLevel level, NaturalSpawner.SpawnState global, Iterable<Entity> entities) {
		if (!AreaGate.entities() || AreaEntities.dead()) return;
		LevelSpawn ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
		ls.reset(global, new Long2ObjectOpenHashMap<>());
		int size = AreaRuntime.areaSize();
		ServerChunkCache cache = level.getChunkSource();
		for (Entity e : entities) {
			if (e instanceof Mob mob && (mob.isPersistenceRequired() || mob.requiresCustomPersistence())) continue;
			MobCategory category = e.getType().getCategory();
			if (category == MobCategory.MISC) continue;
			BlockPos pos = e.blockPosition();
			int cx = pos.getX() >> 4, cz = pos.getZ() >> 4;
			if (cache.getChunkNow(cx, cz) == null) continue;
			ls.counts.computeIfAbsent(AreaGrid.ofChunk(cx, cz, size), k -> new Object2IntOpenHashMap<>()).addTo(category, 1);
		}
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
		ensureAreaArrays(areaCount);
		NaturalSpawner.SpawnState[] states = areaStates;
		List<MobCategory>[] cats = areaCats;
		java.util.Arrays.fill(states, 0, areaCount, null);
		java.util.Arrays.fill(cats, 0, areaCount, List.of());
		NaturalSpawner.SpawnState global = passed;
		boolean doSpawn = global != null && level.getGameRules().get(GameRules.SPAWN_MOBS);
		// фаза в один поток (счётчики Carpet): решается до отбора, от неё зависит и отсечение спавна
		boolean serial = AreaSerial.now();
		// при области < 8 чанков две параллельные области могут быть в радиусе 128 блоков от одного игрока (общий MobCounts)
		if (doSpawn && size < 8) serial = true;
		boolean skip = false;
		boolean trackGlobalCap = false;
		LevelSpawn activeSpawn = null;
		List<MobCategory> globalCats = List.of();
		if (doSpawn) {
			LevelSpawn ls = SPAWN.get(level);
			// состояние пришло не через пересчёт (кэш этапа 0 выключен чужим модом или первый тик): области без счётчиков
			if (ls == null || ls.global != global) {
				ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
				ls.reset(global, new Long2ObjectOpenHashMap<>());
			}
			activeSpawn = ls;
			boolean spawnPersistent = level.getGameTime() % 400L == 0L;
			if (globalMobCap && !PerPlayerSpawnsBridge.active()) {
				List<MobCategory> base = NaturalSpawner.getFilteredSpawningCategories(global, spawnEnemies, spawnPersistent);
				globalCats = AreaGlobalCap.filter(base, Enum::ordinal, c -> global.getMobCategoryCounts().getInt(c),
					ls.globalAdded, MobCategory::getMaxInstancesPerChunk, global.getSpawnableChunkCount());
				trackGlobalCap = !globalCats.isEmpty();
				if (trackGlobalCap) java.util.Arrays.fill(beforeGlobal, 0);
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
			java.util.Arrays.fill(states, 0, areaCount, null);
			java.util.Arrays.fill(cats, 0, areaCount, null);
		} else {
			areaStates = new NaturalSpawner.SpawnState[256];
			@SuppressWarnings("unchecked")
			List<MobCategory>[] freshCats = new List[256];
			areaCats = freshCats;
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
