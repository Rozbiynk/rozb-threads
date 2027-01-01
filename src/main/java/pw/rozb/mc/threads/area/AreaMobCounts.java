package pw.rozb.mc.threads.area;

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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsProps;
import pw.rozb.mc.threads.mixin.area.AreaLocalMobCapAccess;
import pw.rozb.mc.threads.mixin.area.AreaMobCountsAccess;
import pw.rozb.mc.threads.tracker.TrackerRuntime;

import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * Подсчёт мобов по областям для естественного спавна ({@link AreaChunks}): параллельный проход на общем пуле,
 * подсчёт внутри ванильного {@code createState} и запасной второй обход.
 */
final class AreaMobCounts {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	/** Переиспользуемый кэш поиска чанков для {@link Counting} на главном потоке; очищается в {@code finally} и {@link #reset}. */
	private static final ChunkLookupCache<LevelChunk> COUNTING_CACHE = new ChunkLookupCache<>();
	/** Обёртка счёта на время ванильного {@code createState} ({@link #create}); вне его — {@code null}. Главный поток. */
	private static Counting counting;
	/** Класс списка, который ваниль обходила в прошлый раз (сырой список мира или фильтр C2ME). Главный поток. */
	private static Class<?> seenEntities;
	/** Сколько раз подряд счёт внутри {@code createState} не сошёлся; после {@link #FAST_GIVE_UP} — только второй обход. */
	private static int fastMismatches;
	private static final int FAST_GIVE_UP = 3;
	private static final boolean CHECK_FAST = ThreadsProps.flag(ThreadsProps.CHECK_MOB_COUNT);
	private static long fastChecks;
	/** Счёт на потоках пула ({@link MobCountPass}); выключается ключом {@code -Drozb.threads.parallelMobCount=false}. */
	private static final boolean PARALLEL = ThreadsProps.flagDefaultTrue(ThreadsProps.PARALLEL_MOB_COUNT);
	/** Раз во столько пересчётов параллельный счёт сверяется с ванильным обходом и на живом. */
	private static final int PARALLEL_CHECK_EVERY = 1024;
	private static final Map<ServerLevel, MobCountPass> PASSES = new WeakHashMap<>();
	private static boolean parallelOff;
	private static long parallelRuns;

	private AreaMobCounts() {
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

	/**
	 * 26.3: список сущностей, который обходит {@code createState} (его берёт сам ванильный метод). Запоминает класс
	 * списка для параллельного счёта; внутри {@link #create} отдаёт вместо него обёртку счёта по областям.
	 */
	static Iterable<Entity> createStateEntities(Iterable<Entity> entities) {
		seenEntities = entities.getClass();
		Counting c = counting;
		if (c == null) return entities;
		c.entities = entities;
		return c;
	}

	/**
	 * Сверять параллельный счёт мобов с ванильным при каждом пересчёте: свойство стенда или {@code strict} (инвариант
	 * «счётчики сходятся с пересчётом»). Сверка {@link #checkFast} со вторым обходом в инвариант не идёт: второй обход
	 * берёт все загруженные чанки, ванильный счёт — только те, что отдаёт запрос чанка {@code createState}, и на 26.3
	 * они расходятся без всякой гонки.
	 */
	private static boolean checkCounts() {
		return CHECK_FAST || AreaInvariants.on();
	}

	/**
	 * Пересчёт ванильного состояния спавна мира вместе со счётчиками категорий по областям. Обычно — за один обход
	 * ({@link Counting}); если чужой мод переписал цикл {@code createState} и сумма по областям не сошлась с
	 * ванильными счётчиками, — прежним вторым обходом ({@link #recount}).
	 */
	static NaturalSpawner.SpawnState create(ServerLevel level, int spawnableChunkCount, Iterable<Entity> entities,
			NaturalSpawner.ChunkGetter getter, LocalMobCapCalculator mobCaps, AreaChunks.Create original) {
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
		AreaChunkSpawnState.resetLevel(level, s, c.counts);
		if (CHECK_FAST) checkFast(level, s, entities, c.counts);
		return s;
	}

	/**
	 * Пересчёт на потоках пула. {@code null} — посчитать не вышло (нет пула, незнакомая обёртка списка, сбой шага):
	 * вызывающий считает прежним путём; {@code mobCaps} в этом случае не тронут. Сверка с ванильным обходом — каждый
	 * раз под ключом стенда и раз в {@link #PARALLEL_CHECK_EVERY} пересчётов всегда; расхождение — ERROR, параллельный
	 * счёт выключается до перезапуска, в дело идёт ванильный результат.
	 */
	private static NaturalSpawner.SpawnState parallel(ServerLevel level, int spawnableChunkCount, Iterable<Entity> entities,
			NaturalSpawner.ChunkGetter getter, LocalMobCapCalculator mobCaps, AreaChunks.Create original) {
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
		AreaChunkSpawnState.resetLevel(level, r.state(), r.counts());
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
		AreaChunkSpawnState.LevelSpawn ls = AreaChunkSpawnState.get(level);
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
	static void recount(ServerLevel level, NaturalSpawner.SpawnState global, Iterable<Entity> entities) {
		if (!AreaGate.entities() || AreaEntities.dead()) return;
		AreaChunkSpawnState.LevelSpawn ls = AreaChunkSpawnState.getOrCreate(level);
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

	static void forget(ServerLevel level) {
		PASSES.remove(level);
	}

	static void reset() {
		PASSES.clear();
		COUNTING_CACHE.clear();
	}
}
