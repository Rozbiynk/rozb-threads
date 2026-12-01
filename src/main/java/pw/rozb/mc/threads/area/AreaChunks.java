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
import pw.rozb.mc.threads.debugreport.DebugReporter;
import pw.rozb.mc.threads.debugreport.TickStats;
import pw.rozb.mc.threads.mixin.area.AreaLocalMobCapAccess;
import pw.rozb.mc.threads.mixin.area.AreaMobCountsAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * Тик чанков по областям (этап 2.2): естественный спавн и случайные тики. Ванильный
 * {@code tickChunks} идёт как шёл — со всеми вставками ServerCore, Carpet и VMP, — но вызовы «тикнуть чанк спавна» и
 * «тикнуть чанк блоков» главный поток не исполняет, а записывает; перед особыми спавнерами записанное раскладывается
 * по областям и исполняется пулом теми же ванильными методами.
 *
 * <p>Лимит мобов — на область: у области своё состояние спавна со счётчиком категорий по её мобам, а
 * предел — ванильный предел мира целиком. Общего лимита мира как отдельного ограничения нет; лимит на игрока общий
 * (при области 8 игрок не бывает рядом с двумя областями, которые тикают одновременно). Счётчики областей
 * пересчитываются вместе с ванильным состоянием спавна (то есть с периодом кэша этапа 0), между пересчётами растут от
 * собственного спавна области.
 */
public final class AreaChunks {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	private static final int REPORT_PERIOD = 1200;

	private AreaChunks() {
	}

	/** Состояния спавна областей одного мира. Меняет только главный поток вне фазы; поток области берёт своё. */
	private static final class LevelSpawn {
		NaturalSpawner.SpawnState global;
		Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts = new Long2ObjectOpenHashMap<>();
		final Long2ObjectOpenHashMap<NaturalSpawner.SpawnState> states = new Long2ObjectOpenHashMap<>();

		NaturalSpawner.SpawnState state(long area) {
			NaturalSpawner.SpawnState s = states.get(area);
			if (s == null) {
				Object2IntOpenHashMap<MobCategory> c = counts.get(area);
				s = new NaturalSpawner.SpawnState(global.getSpawnableChunkCount(), c != null ? c : new Object2IntOpenHashMap<>(),
					new AreaPotential(global.spawnPotential), global.localMobCapCalculator);
				states.put(area, s);
			}
			return s;
		}
	}

	/** Чанки области на этот тик. Списки — из раскладки ({@link AreaLayout}), не меняются: их делят тики и потоки. */
	private static final class Bucket {
		List<LevelChunk> spawn;
		final List<LevelChunk> tick;
		NaturalSpawner.SpawnState state;
		List<MobCategory> categories = List.of();

		Bucket(List<LevelChunk> spawn, List<LevelChunk> tick) {
			this.spawn = spawn;
			this.tick = tick;
		}
	}

	private static final Map<ServerLevel, LevelSpawn> SPAWN = new WeakHashMap<>();

	/**
	 * Конвейер спавна: попытки спавна идут не в фазе чанков, а в фазе сущностей того же тика — поток области
	 * после своих сущностей, под тем же замком 3×3. Новый моб тикает со следующего тика. Горячие области
	 * ({@link AreaHot}) спавнят по-старому, в фазе чанков: в фазе сущностей они и так задают её длину. Ключ конфига
	 * {@code "spawnInEntities": true} (поле {@link pw.rozb.mc.threads.ThreadsConfig#spawnInEntities()}) или свойство JVM
	 * {@code -Drozb.threads.area.spawnInEntities=true}; по умолчанию выключено.
	 */
	static final boolean DEFER = configKey(pw.rozb.mc.threads.ThreadsConfig::spawnInEntities)
		|| Boolean.getBoolean("rozb.threads.area.spawnInEntities");

	/**
	 * Раскладки без лишней работы (ключ {@code "fastLayouts": true}, поле
	 * {@link pw.rozb.mc.threads.ThreadsConfig#fastLayouts()}, или свойство JVM {@code -Drozb.threads.area.fastLayouts=true};
	 * по умолчанию выключено): раскладка чанков по областям берётся прошлая, если записаны те же чанки в том же порядке
	 * ({@link AreaLayout}), проверка скорости сущностей перед раскладкой сущностей идёт в пуле ({@link AreaEntities}).
	 */
	static final boolean FAST_LAYOUTS = configKey(pw.rozb.mc.threads.ThreadsConfig::fastLayouts)
		|| Boolean.getBoolean("rozb.threads.area.fastLayouts");
	/** Самопроверка: каждый тик, когда раскладка взята прошлая, сверить её с полной пересборкой; расхождение — ERROR. */
	private static final boolean LAYOUT_CHECK = Boolean.getBoolean("rozb.threads.area.layoutCheck");

	static boolean configKey(java.util.function.Predicate<pw.rozb.mc.threads.ThreadsConfig> key) {
		try {
			pw.rozb.mc.threads.ThreadsConfig c = pw.rozb.mc.threads.tracker.TrackerGate.loaded();
			if (c == null) {
				c = pw.rozb.mc.threads.tracker.TrackerGate.load(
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
		|| Boolean.getBoolean("rozb.threads.area.spawnCapSkip");

	/** Прошлая раскладка чанков мира ({@link #FAST_LAYOUTS}). Главный поток. */
	private static final Map<ServerLevel, AreaLayout<LevelChunk>> LAYOUTS = new WeakHashMap<>();
	private static long layoutBuilds, layoutChecks, layoutMismatches;
	private static boolean layoutLogged;

	/** Попытки спавна одного мира, отложенные из фазы чанков в фазу сущностей. Создаёт и забирает главный поток. */
	static final class Deferred {
		final ServerLevel level;
		final ServerChunkCache cache;
		final NaturalSpawner.SpawnState fallback;
		final Long2ObjectOpenHashMap<Bucket> byArea = new Long2ObjectOpenHashMap<>();
		final int size;
		/** Отсекать пустые проверки спавна ({@link #SPAWN_SKIP}); решено перед фазой чанков. */
		final boolean skip;
		int chunks;

		Deferred(ServerLevel level, ServerChunkCache cache, NaturalSpawner.SpawnState fallback, int size, boolean skip) {
			this.level = level;
			this.cache = cache;
			this.fallback = fallback;
			this.size = size;
			this.skip = skip;
		}

		/** Области с отложенным спавном. */
		long[] areas() {
			return byArea.keySet().toLongArray();
		}

		/** Вес области для порядка раздачи: чанки спавна (попытка дороже тика сущности). */
		int weight(long area) {
			Bucket b = byArea.get(area);
			return b == null ? 0 : b.spawn.size() * 2;
		}

		/**
		 * Между фазами главный поток выгружал чанки ({@code chunkMap.tick} в конце тика чанков) и исполнял блоковые
		 * события: спавнить можно только в чанк, который всё ещё загружен этим же объектом. Строки лимита на игрока —
		 * заново (в фазе карта только читается). Главный поток.
		 */
		void prepare() {
			for (Bucket b : byArea.values()) {
				// список общий с раскладкой: выгруженные чанки — в копию, сам список не трогать
				List<LevelChunk> s = b.spawn;
				ArrayList<LevelChunk> kept = null;
				for (int i = 0, n = s.size(); i < n; i++) {
					LevelChunk c = s.get(i);
					boolean loaded = cache.getChunkNow(c.getPos().x(), c.getPos().z()) == c;
					if (kept != null) {
						if (loaded) kept.add(c);
					} else if (!loaded) {
						kept = new ArrayList<>(s.subList(0, i));
					}
				}
				if (kept != null) b.spawn = kept;
			}
			Map<ServerPlayer, LocalMobCapCalculator.MobCounts> perPlayer = fallback.localMobCapCalculator.playerMobCounts;
			for (ServerPlayer p : level.players()) perPlayer.computeIfAbsent(p, k -> new LocalMobCapCalculator.MobCounts());
		}

		/** Спавн области: поток области в фазе сущностей или главный поток без фазы ({@link #runSerial}). */
		void spawn(long area) {
			Bucket b = byArea.get(area);
			if (b == null) return;
			spawnArea(cache, b, fallback, area, size, skip);
		}
	}

	/** Отложенное последним тиком чанков; забирает фаза сущностей того же мира. Главный поток. */
	private static Deferred deferred;
	private static boolean deferLogged;
	private static long deferredChunksSum, hotAreasSum;

	/** Забрать отложенный спавн мира для фазы сущностей ({@code null} — нечего). Главный поток. */
	static Deferred takeDeferred(ServerLevel level) {
		Deferred d = deferred;
		if (d == null || d.level != level) return null;
		deferred = null;
		d.prepare();
		return d;
	}

	/** Отложенный спавн исполнить главным потоком без фазы — ванильный путь (фаза сущностей не пошла). */
	static void runSerial(Deferred d) {
		if (d == null) return;
		AreaSpawn.begin(d.level);
		try {
			for (long a : d.areas()) d.spawn(a);
		} finally {
			AreaSpawn.end();
		}
	}

	/** Отложенное не забрала ни одна фаза сущностей (мир не тикал сущности): исполнить сейчас. Главный поток. */
	private static void flushDeferred() {
		Deferred d = deferred;
		if (d == null) return;
		deferred = null;
		d.prepare();
		runSerial(d);
	}

	// запись одного tickChunks: главный поток, миры идут по очереди
	private static boolean collecting;
	private static Thread collector;
	private static final ArrayList<LevelChunk> spawnChunks = new ArrayList<>(), tickChunks = new ArrayList<>();
	private static long timeDiff;
	private static int tickSpeed;
	private static NaturalSpawner.SpawnState passed;

	private static long ticks, areasSum, parallelSum, spawnSum, tickSum, phaseNanos, maxPhaseNanos, safepoints, barrierSum;
	// замер фазы только по тикам, где области были (остальные миры пустые и среднее размывают)
	private static long workTicks, workNanosSum, maxAreaNanosSum;

	/** Начало {@code tickChunks} мира: дальше вызовы тика чанков записываются. */
	public static void begin() {
		flushDeferred();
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
		Entity current;
		Consumer<LevelChunk> out;
		long lastArea;
		Object2IntOpenHashMap<MobCategory> lastCounts;
		// последний запрошенный чанк: сущности идут по секциям, соседние в списке обычно из одного чанка, а поиск
		// чанка (holder и его future) — половина стоимости всего обхода. За один обход чанки не меняются.
		long lastKey;
		LevelChunk lastChunk;
		boolean lastAsked;
		LevelChunk found;

		Counting(Iterable<Entity> entities, NaturalSpawner.ChunkGetter getter, int size) {
			this.entities = entities;
			this.getter = getter;
			this.size = size;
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
			if (lastAsked && chunkKey == lastKey) {
				LevelChunk c = lastChunk;
				if (c != null) {
					output.accept(c);
					count(c);
				}
				return;
			}
			Consumer<LevelChunk> outer = out;
			out = output;
			found = null;
			lastAsked = false;
			try {
				getter.query(chunkKey, this);
			} finally {
				out = outer;
			}
			lastKey = chunkKey;
			lastChunk = found;
			lastAsked = true;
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
	private static final boolean CHECK_FAST = Boolean.getBoolean("rozb.threads.checkMobCount");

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
		if (fastMismatches >= FAST_GIVE_UP) {
			NaturalSpawner.SpawnState s = original.call(entities, getter, mobCaps);
			recount(level, s, entities);
			return s;
		}
		if (PARALLEL && !parallelOff) {
			NaturalSpawner.SpawnState s = parallel(level, spawnableChunkCount, entities, getter, mobCaps, original);
			if (s != null) return s;
		}
		Counting c = new Counting(entities, getter, AreaRuntime.areaSize());
		NaturalSpawner.SpawnState s;
		counting = c;
		try {
			s = original.call(c, c, mobCaps);
		} finally {
			counting = null;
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
		ls.global = s;
		ls.counts = c.counts;
		ls.states.clear();
		if (CHECK_FAST) checkFast(level, s, entities, c.counts);
		return s;
	}

	/** Счёт на потоках пула ({@link MobCountPass}); выключается ключом {@code -Drozb.threads.parallelMobCount=false}. */
	private static final boolean PARALLEL = !"false".equals(System.getProperty("rozb.threads.parallelMobCount"));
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
			if (seenEntities == null) return null;
			r = PASSES.computeIfAbsent(level, l -> new MobCountPass()).run(level, spawnableChunkCount, seenEntities, getter, mobCaps,
				AreaRuntime.areaSize());
		} catch (RuntimeException e) {
			LOG.error("Параллельный счёт мобов упал, выключаю до перезапуска", e);
			parallelOff = true;
			// счётчики по игрокам могли быть заполнены частично: ванильный обход берёт свежие
			NaturalSpawner.SpawnState v = original.call(entities, getter, new LocalMobCapCalculator(level.getChunkSource().chunkMap));
			recount(level, v, entities);
			return v;
		}
		if (r == null) return null;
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
			if (run % 6000 == 0) LOG.info("Параллельный счёт мобов: сверка с ванильным на пересчёте {} — совпало ({})", run + 1, r.total());
		}
		LevelSpawn ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
		ls.global = r.state();
		ls.counts = r.counts();
		ls.states.clear();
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
			LOG.info("Счёт мобов по областям: сверка {} — совпало ({} областей)", fastChecks, fast.size());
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
		ls.global = global;
		ls.counts = new Long2ObjectOpenHashMap<>();
		ls.states.clear();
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
		Long2ObjectLinkedOpenHashMap<Bucket> byArea = new Long2ObjectLinkedOpenHashMap<>(layout.areaCount());
		for (int k = 0, n = layout.areaCount(); k < n; k++) byArea.put(layout.area(k), new Bucket(layout.spawn(k), layout.tick(k)));
		NaturalSpawner.SpawnState global = passed;
		boolean doSpawn = global != null && level.getGameRules().get(GameRules.SPAWN_MOBS);
		// фаза в один поток (счётчики Carpet): решается до отбора, от неё зависит и отсечение спавна
		boolean serial = AreaSerial.now();
		boolean skip = false;
		if (doSpawn) {
			LevelSpawn ls = SPAWN.get(level);
			// состояние пришло не через пересчёт (кэш этапа 0 выключен чужим модом или первый тик): области без счётчиков
			if (ls == null || ls.global != global) {
				ls = SPAWN.computeIfAbsent(level, l -> new LevelSpawn());
				ls.global = global;
				ls.counts.clear();
				ls.states.clear();
			}
			boolean spawnPersistent = level.getGameTime() % 400L == 0L;
			for (var e : byArea.long2ObjectEntrySet()) {
				Bucket b = e.getValue();
				if (b.spawn.isEmpty()) continue;
				b.state = ls.state(e.getLongKey());
				// отбор категорий — главным потоком: в нём стоят вставки ServerCore
				b.categories = NaturalSpawner.getFilteredSpawningCategories(b.state, spawnEnemies, spawnPersistent);
			}
			// лимит на игрока: строки игроков заводит главный поток, в фазе карта только читается
			Map<ServerPlayer, LocalMobCapCalculator.MobCounts> perPlayer = global.localMobCapCalculator.playerMobCounts;
			for (ServerPlayer p : level.players()) perPlayer.computeIfAbsent(p, k -> new LocalMobCapCalculator.MobCounts());
			skip = SPAWN_SKIP && AreaSpawnSkip.usable(global, size, serial);
			// конвейер спавна: попытки всех областей, кроме горячих, — в фазу сущностей
			if (DEFER) {
				Deferred d = null;
				int hot = 0;
				for (var it = byArea.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
					var e = it.next();
					Bucket b = e.getValue();
					if (b.spawn.isEmpty()) continue;
					if (AreaEntities.hot(level, e.getLongKey())) {
						hot++;
						continue;
					}
					if (d == null) d = new Deferred(level, cache, global, size, skip);
					Bucket s = new Bucket(b.spawn, List.of());
					s.state = b.state;
					s.categories = b.categories;
					d.byArea.put(e.getLongKey(), s);
					d.chunks += b.spawn.size();
					b.spawn = List.of();
					if (b.tick.isEmpty()) it.remove();
				}
				hotAreasSum += hot;
				if (d != null) {
					deferredChunksSum += d.chunks;
					deferred = d;
					if (!deferLogged) {
						deferLogged = true;
						LOG.info("Конвейер спавна: попытки спавна идут в фазе сущностей, кроме горячих областей");
					}
				}
			}
			// снимки для попытки спавна: раскладка игроков и пределы категорий
			AreaSpawn.begin(level);
		}
		long diff = timeDiff;
		int speed = tickSpeed;
		NaturalSpawner.SpawnState fallback = global;
		AreaPhase phase = AreaRuntime.phase();
		phase.serial(serial);
		boolean skipHere = skip;
		// вес области — чанки спавна (попытка спавна дороже случайных тиков) и чанки блоков
		long[] order = AreaOrder.heavyFirst(byArea.keySet().toLongArray(), a -> {
			Bucket w = byArea.get(a);
			return w.spawn.size() * 2 + w.tick.size();
		});
		if (order.length == 0) {
			// весь спавн ушёл в фазу сущностей, а чанков блоков нет: тик мира без фазы, но в среднее «на тик» он входит
			// (отложенные чанки уже посчитаны в deferredChunksSum)
			AreaSpawn.end();
			ticks++;
			spawnSum += spawnChunks.size();
			spawnChunks.clear();
			tickChunks.clear();
			if (ticks >= REPORT_PERIOD) report();
			return;
		}
		boolean debug = DebugReporter.on();
		String dim = debug ? level.dimension().identifier().toString() : null;
		if (debug) DebugReporter.phaseDim(dim);
		AreaPhase.Result r = phase.run(order, a -> {
			Bucket b = byArea.get(a);
			spawnArea(cache, b, fallback, a, size, skipHere);
			for (int i = 0; i < b.tick.size(); i++) {
				level.tickChunk(b.tick.get(i), speed);
				// встряска (стенд): пауза между чанками области
				if (AreaShake.GLOBAL != null) AreaShake.GLOBAL.pause();
			}
		}, AreaRuntime::pump, AreaEntities.timeoutNanos());
		AreaSpawn.end();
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
		areasSum += r.areas();
		parallelSum += r.maxParallel();
		spawnSum += spawnChunks.size();
		tickSum += tickChunks.size();
		safepoints += r.safepoints();
		phaseNanos += r.nanos();
		maxPhaseNanos = Math.max(maxPhaseNanos, r.nanos());
		workTicks++;
		workNanosSum += r.workNanos();
		maxAreaNanosSum += r.maxAreaNanos();
		spawnChunks.clear();
		tickChunks.clear();
		if (ticks >= REPORT_PERIOD) report();
	}

	/** Чанки спавна области: ванильный вызов на каждый, с отсечением пустых проверок ({@link AreaSpawnSkip}) или без. */
	private static void spawnArea(ServerChunkCache cache, Bucket b, NaturalSpawner.SpawnState fallback, long area, int size, boolean skip) {
		NaturalSpawner.SpawnState state = b.state != null ? b.state : fallback;
		if (skip) {
			AreaSpawnSkip.spawn(cache, b.spawn, b.categories, state, area, size);
			return;
		}
		for (int i = 0; i < b.spawn.size(); i++) {
			cache.tickSpawningChunk(b.spawn.get(i), b.categories, state);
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
				if (layoutChecks % 6000 == 1) LOG.info("Раскладка чанков: сверка {} с полной пересборкой — совпало ({} областей)",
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
			LOG.info("Раскладка чанков по областям пересобирается, только когда записанные чанки сменились (fastLayouts){}",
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
			new Object[] {ticks, avg(spawnSum), avg(tickSum), avg(areasSum), avg(parallelSum), String.format("%.2f", phaseNanos / 1e6 / ticks),
			String.format("%.2f", maxPhaseNanos / 1e6), avg(barrierSum), safepoints, workTicks, perWork(phaseNanos), perWork(workNanosSum), perWork(maxAreaNanosSum)}).getMessage();
		line += "; " + AreaSpawn.report(ticks);
		if (SPAWN_SKIP) line += "; " + AreaSpawnSkip.report(ticks);
		if (FAST_LAYOUTS) line += String.format("; раскладка чанков: пересборок %.2f на тик", (double) layoutBuilds / Math.max(1, ticks));
		if (DEFER) line += String.format("; спавн в фазе сущностей: чанков %.1f на тик, горячих областей со спавном %.1f",
			(double) deferredChunksSum / Math.max(1, ticks), (double) hotAreasSum / Math.max(1, ticks));
		LOG.info(line);
		AreaGate.chunksLine(line);
		ticks = areasSum = parallelSum = spawnSum = tickSum = phaseNanos = maxPhaseNanos = safepoints = barrierSum = 0;
		deferredChunksSum = hotAreasSum = 0;
		layoutBuilds = 0;
		workTicks = workNanosSum = maxAreaNanosSum = 0;
	}

	private static String perWork(long nanos) {
		return String.format("%.2f", nanos / 1e6 / Math.max(1, workTicks));
	}

	private static String avg(long sum) {
		return String.format("%.1f", (double) sum / Math.max(1, ticks));
	}
}
