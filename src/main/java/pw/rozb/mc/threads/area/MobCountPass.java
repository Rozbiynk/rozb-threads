package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMaps;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.PotentialCalculator;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.chunk.LevelChunk;
import pw.rozb.mc.threads.mixin.area.AreaDistanceManagerAccess;
import net.minecraft.world.attribute.EnvironmentAttributes;
import pw.rozb.mc.threads.mixin.area.AreaSimulationTrackerAccess;
import pw.rozb.mc.threads.mixin.area.AreaSpawnStateAccess;
import pw.rozb.mc.threads.tracker.TrackerPool;
import pw.rozb.mc.threads.tracker.TrackerRuntime;

import java.util.ArrayList;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Счёт мобов для спавна ({@code NaturalSpawner.createState}) на потоках пула. Главный поток складывает сущности мира
 * в массив, не читая самих объектов; потоки пула разбирают массив кусками и делают для каждой сущности то же, что
 * ванильный цикл: отбор C2ME по дальности симуляции, пропуск «постоянных» мобов и категории {@code MISC}, поиск
 * готового чанка тем же запросом. На 26.3 биом читает главный после барьера. Куски пишут только в свои накопители. После барьера главный
 * поток сливает их <b>в порядке массива</b>: заряды цены спавна и счётчики по игрокам попадают в ванильные объекты
 * в том же порядке, что и при ванильном обходе, и состояние спавна собирается ванильным конструктором.
 *
 * <p>Пока идёт шаг, главный поток стоит на барьере, мир никто не меняет: чтение сущностей, карты дальности симуляции
 * и держателей чанков из потоков пула — только чтение. Незнакомая обёртка списка сущностей, нет пула, ошибка или
 * таймаут шага — {@code null}: считает прежний путь. Ошибка или таймаут шага останавливают общий пул, а с ним и
 * параллельную фазу трекера — об этом {@link TrackerRuntime#sharedStepFailed} пишет ERROR и отказ этапа 1.
 */
final class MobCountPass {
	private static final String C2ME_FILTER = "com.ishland.c2me.base.common.util.FilteringIterable";
	private static final MobCategory[] CATS = MobCategory.values();
	private static final int CHUNK = 512;
	private static final long TIMEOUT_NANOS = 5_000_000_000L;

	/**
	 * Прямой кэш готовых чанков одного потока пула на один проход {@link #run}: сущности в {@code getAllEntities()}
	 * разбросаны по разным чанкам, поэтому кэш на 1 запись почти всегда промахивается в C2ME. Кэширует и отсутствие
	 * чанка ({@code state == 2}); очищается по списку занятых слотов сразу после барьера, чтобы не держать ссылки.
	 */
	private static final class ChunkCache {
		private static final int SIZE = 2048;
		private static final int SHIFT = 53; // 64 - 11
		private final long[] keys = new long[SIZE];
		private final LevelChunk[] vals = new LevelChunk[SIZE];
		/** {@code 0} — пусто, {@code 1} — чанк есть, {@code 2} — чанка нет ({@code null}). */
		private final byte[] state = new byte[SIZE];
		private final int[] used = new int[SIZE];
		private int usedN;
		private int runId;

		static int slot(long key) {
			return (int) ((key * 0x9E3779B97F4A7C15L) >>> SHIFT);
		}

		void prepare(int id) {
			if (runId != id) {
				clear();
				runId = id;
			}
		}

		void clear() {
			LevelChunk[] v = vals;
			byte[] s = state;
			int[] u = used;
			for (int i = 0, n = usedN; i < n; i++) {
				int idx = u[i];
				v[idx] = null;
				s[idx] = 0;
			}
			usedN = 0;
		}
	}

	/** Итог: ванильное состояние спавна и счётчики категорий по областям. */
	record Result(NaturalSpawner.SpawnState state, Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts,
			Object2IntOpenHashMap<MobCategory> total, int charges) {
	}

	/** Накопитель одного куска массива. Пишет один поток пула, читает главный после барьера. */
	static final class Part implements Consumer<LevelChunk> {
		final int[] counts = new int[CATS.length];
		final Long2ObjectOpenHashMap<int[]> areas = new Long2ObjectOpenHashMap<>();
		final ArrayList<LevelChunk> mobChunks = new ArrayList<>();
		final ByteArrayList mobCats = new ByteArrayList();
		final ArrayList<int[]> rows = new ArrayList<>();
		//#if MC>=26.3
		final ArrayList<Entity> candidates = new ArrayList<>();
		//#else
		//$ final ArrayList<BlockPos> chargePos = new ArrayList<>();
		//$ final DoubleArrayList charges = new DoubleArrayList();
		//#endif
		LevelChunk found;

		int[] row(long area) {
			int[] row = areas.get(area);
			if (row != null) return row;
			int n = areas.size();
			if (n == rows.size()) rows.add(new int[CATS.length]);
			else java.util.Arrays.fill(rows.get(n), 0);
			row = rows.get(n);
			areas.put(area, row);
			return row;
		}

		void reset() {
			//#if MC>=26.3
			candidates.clear();
			//#endif
			java.util.Arrays.fill(counts, 0);
			areas.clear();
			mobChunks.clear();
			mobCats.clear();
			//#if MC<26.3
			//$ chargePos.clear();
			//$ charges.clear();
			//#endif
			found = null;
		}

		@Override
		public void accept(LevelChunk chunk) {
			found = chunk;
		}
	}

	private volatile boolean cancelled;
	private Entity[] buf = new Entity[4096];
	private Part[] parts = new Part[0];
	private Class<?> rawClass;
	private int runId;
	private final CopyOnWriteArrayList<ChunkCache> allCaches = new CopyOnWriteArrayList<>();
	private final ThreadLocal<ChunkCache> threadCache = ThreadLocal.withInitial(() -> {
		ChunkCache c = new ChunkCache();
		allCaches.add(c);
		return c;
	});

	Result run(ServerLevel level, int spawnableChunkCount, Class<?> entitiesClass, NaturalSpawner.ChunkGetter getter,
			LocalMobCapCalculator localMobCap, int areaSize) {
		if (cancelled) return null;
		TrackerPool pool = TrackerRuntime.sharedPool();
		if (pool == null) return null;
		Iterable<Entity> raw = level.getAllEntities();
		if (rawClass == null) rawClass = raw.getClass();
		Long2ByteMap sim;
		if (entitiesClass == rawClass) {
			sim = null;
		} else if (entitiesClass.getName().equals(C2ME_FILTER)) {
			sim = ((AreaSimulationTrackerAccess) ((AreaDistanceManagerAccess) level.getChunkSource().chunkMap.getDistanceManager())
				.rozbThreads$simulationChunkTracker()).rozbThreads$chunks();
		} else {
			return null;
		}
		int n = 0;
		Entity[] b = buf;
		for (Entity e : raw) {
			if (n == b.length) buf = b = java.util.Arrays.copyOf(b, n * 2);
			b[n++] = e;
		}
		int chunks = (n + CHUNK - 1) / CHUNK;
		if (parts.length < chunks) {
			Part[] p = java.util.Arrays.copyOf(parts, Math.max(chunks, parts.length * 2));
			for (int i = parts.length; i < p.length; i++) p[i] = new Part();
			parts = p;
		}
		final Entity[] all = b;
		final int total = n;
		final Part[] ps = parts;
		final int id = ++runId;
		TrackerPool.StepResult r;
		try {
			r = pool.run("счёт мобов", chunks, 1, c -> count(all, c * CHUNK, Math.min(total, c * CHUNK + CHUNK), ps[c], sim,
				getter, areaSize, threadCache.get(), id), TIMEOUT_NANOS);
		} catch (RuntimeException e) {
			java.util.Arrays.fill(all, 0, n, null);
			return null;
		}
		// После таймаута рабочий ещё может читать all и писать в Part. Весь проход уходит
		// из кэша мира, его буферы больше не выдаются и не очищаются под работником.
		if (r.outcome() == TrackerPool.Outcome.TIMEOUT) cancelled = true;
		else java.util.Arrays.fill(all, 0, n, null);
		if (r.outcome() != TrackerPool.Outcome.DONE) {
			// пул после сбоя мёртв — с ним выключается и параллельная фаза трекера: ERROR и отказ этапа в сводке
			threadCache.remove();
			try {
				TrackerRuntime.sharedStepFailed("счёт мобов", pool, r);
			} finally {
				// После записи стеков отпускаем и ThreadLocal остановленного пула.
				pool.close();
			}
			return null;
		}
		// все потоки пула на барьере: освобождаем ссылки на чанки до следующего тика
		for (ChunkCache cc : allCaches) cc.clear();

		PotentialCalculator potential = new PotentialCalculator();
		int[] sum = new int[CATS.length];
		Long2ObjectOpenHashMap<Object2IntOpenHashMap<MobCategory>> counts = new Long2ObjectOpenHashMap<>();
		int charges = 0;
		for (int c = 0; c < chunks; c++) {
			Part p = ps[c];
			//#if MC>=26.3
			// Биом на границе может запросить соседний чанк через ServerChunkCache.getChunk.
			// В пуле этот вызов ждёт главного, который сам ждёт пул.
			for (int k = 0, size = p.candidates.size(); k < size; k++) {
				Entity e = p.candidates.get(k);
				BlockPos pos = e.blockPosition();
				MobSpawnSettings.MobSpawnCost cost = e.level().environmentAttributes()
					.getValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, pos).getMobSpawnCost(e.getType());
				if (cost != null) {
					potential.addCharge(pos, cost.charge());
					charges++;
				}
			}
			//#else
			//$ for (int k = 0, size = p.chargePos.size(); k < size; k++) potential.addCharge(p.chargePos.get(k), p.charges.getDouble(k));
			//$ charges += p.chargePos.size();
			//#endif
			for (int k = 0, size = p.mobChunks.size(); k < size; k++) {
				localMobCap.addMob(p.mobChunks.get(k).getPos(), CATS[p.mobCats.getByte(k)]);
			}
			for (int k = 0; k < sum.length; k++) sum[k] += p.counts[k];
			for (var e : Long2ObjectMaps.fastIterable(p.areas)) {
				Object2IntOpenHashMap<MobCategory> m = counts.get(e.getLongKey());
				if (m == null) counts.put(e.getLongKey(), m = new Object2IntOpenHashMap<>());
				int[] v = e.getValue();
				for (int k = 0; k < v.length; k++) if (v[k] != 0) m.addTo(CATS[k], v[k]);
			}
			p.reset();
		}
		Object2IntOpenHashMap<MobCategory> totals = new Object2IntOpenHashMap<>();
		for (int k = 0; k < sum.length; k++) if (sum[k] != 0) totals.put(CATS[k], sum[k]);
		NaturalSpawner.SpawnState state = AreaSpawnStateAccess.rozbThreads$create(spawnableChunkCount, totals, potential, localMobCap);
		return new Result(state, counts, totals, charges);
	}

	/** Кусок массива: то же, что тело ванильного цикла {@code createState}, но в накопитель куска. Поток пула. */
	private void count(Entity[] all, int from, int to, Part p, Long2ByteMap sim, NaturalSpawner.ChunkGetter getter,
			int areaSize, ChunkCache cc, int runId) {
		cc.prepare(runId);
		long[] ck = cc.keys;
		LevelChunk[] cv = cc.vals;
		byte[] cs = cc.state;
		long lastArea = 0;
		int[] lastCounts = null;
		for (int i = from; i < to; i++) {
			if (cancelled) return;
			Entity e = all[i];
			if (sim != null && !sim.containsKey(e.chunkPosition().pack())) continue;
			if (e instanceof Mob mob && (mob.isPersistenceRequired() || mob.requiresCustomPersistence())) continue;
			MobCategory category = e.getType().getCategory();
			if (category == MobCategory.MISC) continue;
			BlockPos pos = e.blockPosition();
			long key = ChunkPos.pack(pos);
			int slot = ChunkCache.slot(key);
			byte st = cs[slot];
			LevelChunk chunk;
			if (st != 0 && ck[slot] == key) {
				chunk = st == 1 ? cv[slot] : null;
			} else {
				p.found = null;
				getter.query(key, p);
				if (cancelled) return;
				chunk = p.found;
				if (st == 0) cc.used[cc.usedN++] = slot;
				ck[slot] = key;
				cv[slot] = chunk;
				cs[slot] = chunk != null ? (byte) 1 : (byte) 2;
			}
			if (chunk == null) continue;
			//#if MC>=26.3
			p.candidates.add(e);
			//#else
			//$ // 26.2: настройки спавна — биом шума чанка в точке (NaturalSpawner.getRoughBiome)
			//$ MobSpawnSettings.MobSpawnCost cost = chunk.getNoiseBiome(net.minecraft.core.QuartPos.fromBlock(pos.getX()),
			//$ 		net.minecraft.core.QuartPos.fromBlock(pos.getY()), net.minecraft.core.QuartPos.fromBlock(pos.getZ())).value()
			//$ 	.getMobSettings().getMobSpawnCost(e.getType());
			//$ if (cost != null) {
			//$ 	p.chargePos.add(pos);
			//$ 	p.charges.add(cost.charge());
			//$ }
			//#endif
			if (e instanceof Mob) {
				p.mobChunks.add(chunk);
				p.mobCats.add((byte) category.ordinal());
			}
			p.counts[category.ordinal()]++;
			ChunkPos cp = chunk.getPos();
			long area = AreaGrid.ofChunk(cp.x(), cp.z(), areaSize);
			int[] a = lastCounts;
			if (a == null || area != lastArea) {
				a = p.row(area);
				lastArea = area;
				lastCounts = a;
			}
			a[category.ordinal()]++;
		}
	}
}
