package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LocalMobCapCalculator;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsProps;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Отсечение заведомо пустых проверок естественного спавна (ключ {@code spawnCapSkip}, опытный; 
 * «Спавн: отсекать раньше»). Ванильный {@code tickSpawningChunk} для каждого чанка спавна по каждой категории спрашивает
 * лимит на игрока ({@code canSpawnForCategoryLocal}: у VMP — игроки рядом с чанком по его карте областей, расстояние до
 * каждого, строка счётчиков игрока). Когда мобов у игроков уже под предел, ответ «нет» на все категории, и это вся
 * работа чанка — но она идёт на каждом из 14 тыс. чанков спавна каждый тик.
 *
 * <p>Здесь поток области перед своими чанками спавна один раз собирает игроков, которые могут достать до области
 * (надмножество: все игроки мира ближе 128 блоков до прямоугольника центров её чанков, наблюдатели тоже), и для каждого
 * — маску категорий, которые его строка ещё пропускает ({@code MobCounts.canSpawn} — тот же метод, что зовёт ваниль;
 * строки нет — пропускает всё). Чанку отдаётся ванильный вызов с подсписком категорий: только те, что пропускает хоть
 * один из собранных игроков, достающий до центра этого чанка (та же формула расстояния, что у VMP). Пустой подсписок —
 * ваниль сама не входит ни в {@code canSpawnEntitiesInChunk}, ни в {@code spawnForChunk}; обитаемое время чанка и гроза
 * идут как шли.
 *
 * <p>Почему исход тот же. Убранная категория — та, для которой ванильная проверка в этом чанке дала бы «нет»: игроки,
 * которых видит ваниль, — подмножество собранных, а у каждого собранного, достающего до чанка, строка уже не пропускает
 * категорию. Счётчики игроков за фазу только растут (новые мобы; пересчёт — только главным потоком между фазами),
 * поэтому «нет», полученное до чанка, остаётся «нет» и в момент ванильной проверки. Случайные числа берутся только
 * после «да» ({@code spawnCategoryForChunk}), поэтому ни одно не пропущено и не сдвинуто: тот же порядок категорий,
 * те же попытки, те же числа там, где попытка возможна. Места игроков в фазе меняет только главный поток в точке
 * безопасности или поток области, сдвинувший игрока ({@link AreaSpawn#epoch}): после этого игроки собираются заново.
 * При области 8 чанков игрок у чанков одной области не может стоять в замке другой одновременно тикающей области, то
 * есть сдвинуть его посреди её спавна некому; при области меньше 8 отсечение не включается.
 *
 * <p>Только с VMP: у ванильного калькулятора список «игроки у чанка» кэшируется в самом состоянии спавна, а состояние
 * между пересчётами живёт два тика (кэш этапа 0) — в кэше могут остаться игроки с прошлого места. VMP кэша не держит и
 * читает места игроков в момент проверки; признак VMP — его карта строк счётчиков ({@code Reference2ReferenceOpenHashMap}
 * вместо {@code HashMap}). Без VMP, при счётчиках Carpet (фаза в один поток) — ванильные вызовы как были.
 *
 * <p>Самопроверка — {@code -Drozb.threads.area.spawnSkipCheck=true}: для каждой убранной категории ванильный
 * {@code LocalMobCapCalculator.canSpawn} у этого чанка обязан дать «нет»; «да» — ERROR, и чанк получает полный список.
 */
public final class AreaSpawnSkip {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	/** Квадрат дальности лимита на игрока: ваниль — {@code < 16384}, VMP — {@code <= 16384} до центра чанка. */
	static final double REACH_SQ = 16384.0;
	/** Запас для прямоугольника области: отбор по нему — только сужение перебора, не решение. */
	static final double AREA_REACH_SQ = REACH_SQ + 1.0;
	/** Самая маленькая область, при которой игрок у одной области не стоит в замке другой, тикающей одновременно. */
	static final int MIN_AREA = 8;
	private static final int MAX_CATEGORIES = 16;
	private static final boolean CHECK = ThreadsProps.flag(ThreadsProps.AREA_SPAWN_SKIP_CHECK);

	private static final LongAdder CHUNKS = new LongAdder(), SKIPPED = new LongAdder(), DROPPED = new LongAdder();
	private static final AtomicLong MISMATCHES = new AtomicLong();
	// главный поток
	private static boolean onLogged, offLogged;

	private AreaSpawnSkip() {
	}

	/**
	 * Можно ли отсекать в этой фазе: VMP на месте, область не меньше {@link #MIN_AREA}, фаза не в один поток (счётчики
	 * Carpet видят список категорий в начале {@code spawnForChunk}). Главный поток, перед фазой.
	 */
	static boolean usable(NaturalSpawner.SpawnState state, int areaSize, boolean serial) {
		if (serial || areaSize < MIN_AREA || state == null) return false;
		boolean vmp = state.localMobCapCalculator.playerMobCounts instanceof Reference2ReferenceOpenHashMap;
		if (!vmp && !offLogged) {
			offLogged = true;
			ThreadsLog.detail(LOG, "Отсечение пустых проверок спавна (spawnCapSkip) не работает: нет VMP (лимит на игрока ванильный, со своим кэшем)");
		} else if (vmp && !onLogged) {
			onLogged = true;
			ThreadsLog.detail(LOG, "Отсечение пустых проверок спавна (spawnCapSkip): чанки, где лимит на игрока исчерпан, ванильная проверка не "
				+ "обходит{}", CHECK ? "; самопроверка включена" : "");
		}
		return vmp;
	}

	/**
	 * Переиспользуемый буфер потока области для {@link #spawn}: игроки у области, маски их строк и кэш подсписков
	 * категорий по маске (чтобы не аллоцировать массивы на каждой из сотен областей каждый тик).
	 */
	private static final class Near {
		List<MobCategory> categories;
		int full;
		double minX, minZ, maxX, maxZ;
		double[] x = new double[8], z = new double[8];
		int[] mask = new int[8];
		int count;
		int anyMask;
		int epoch;
		@SuppressWarnings("unchecked")
		List<MobCategory>[] byMask = new List[128];
		List<MobCategory> cachedCats;

		void init(List<MobCategory> categories, long area, int size) {
			this.categories = categories;
			this.full = (1 << categories.size()) - 1;
			int cx = AreaGrid.x(area) * size, cz = AreaGrid.z(area) * size;
			minX = center(cx);
			minZ = center(cz);
			maxX = center(cx + size - 1);
			maxZ = center(cz + size - 1);
			if (byMask.length <= full) byMask = new List[full + 1];
			if (cachedCats != categories) {
				java.util.Arrays.fill(byMask, 0, byMask.length, null);
				cachedCats = categories;
			}
		}

		/** Собрать игроков заново (начало области, точка безопасности, сдвинутый игрок). {@code false} — снимка нет. */
		boolean collect(int epoch) {
			this.epoch = epoch;
			count = 0;
			anyMask = 0;
			AreaSpawn.SkipSnapshot snap = AreaSpawn.skipSnapshot();
			if (snap == null) return false;
			double[] sx = snap.x, sz = snap.z;
			LocalMobCapCalculator.MobCounts[] srows = snap.rows;
			int sn = snap.count;
			int catN = categories.size();
			for (int p = 0; p < sn; p++) {
				double px = sx[p], pz = sz[p];
				// не число в месте — ни ваниль, ни VMP такого игрока у чанка не видят
				if (!(boxDistSq(minX, minZ, maxX, maxZ, px, pz) <= AREA_REACH_SQ)) continue;
				LocalMobCapCalculator.MobCounts row = srows[p];
				int m = full;
				if (row != null) {
					m = 0;
					for (int i = 0; i < catN; i++) if (row.canSpawn(categories.get(i))) m |= 1 << i;
				}
				if (m == 0) continue; // игрок не пропускает ни одну категорию — проверять его для чанков незачем
				if (count == x.length) {
					x = java.util.Arrays.copyOf(x, count * 2);
					z = java.util.Arrays.copyOf(z, count * 2);
					mask = java.util.Arrays.copyOf(mask, count * 2);
				}
				x[count] = px;
				z[count] = pz;
				mask[count] = m;
				anyMask |= m;
				count++;
			}
			return true;
		}

		/** Маска категорий, которые ещё могут пройти лимит на игрока в чанке. */
		int chunkMask(int chunkX, int chunkZ) {
			return AreaSpawnSkip.chunkMask(chunkX, chunkZ, x, z, mask, count, full);
		}
	}

	private static Near scratch() {
		Object o = AreaSpawn.skipScratch();
		if (o instanceof Near n) return n;
		Near n = new Near();
		AreaSpawn.skipScratch(n);
		return n;
	}

	/**
	 * Чанки спавна одной области (диапазон {@code [from, to)} в плоском массиве {@link AreaLayout}): ванильный
	 * {@code tickSpawningChunk} на каждый, со списком категорий без заведомо пустых.
	 */
	static void spawn(ServerChunkCache cache, AreaLayout<LevelChunk> layout, int from, int to,
			List<MobCategory> categories, NaturalSpawner.SpawnState state, long area, int size) {
		int chunkCount = to - from;
		int n = categories.size();
		if (n == 0 || n > MAX_CATEGORIES || chunkCount <= 0) {
			for (int i = from; i < to; i++) {
				//#if MC>=26.3
				cache.tickSpawningChunk(layout.spawnAt(i), categories, state);
				//#else
				//$ cache.tickSpawningChunk(layout.spawnAt(i), AreaChunks.spawnTimeDiff(), categories, state);
				//#endif
			}
			return;
		}
		LocalMobCapCalculator calc = state.localMobCapCalculator;
		Near near = scratch();
		near.init(categories, area, size);
		boolean have = near.collect(AreaSpawn.epoch());
		List<MobCategory>[] byMask = near.byMask;
		long skipped = 0, dropped = 0;
		for (int i = from; i < to; i++) {
			LevelChunk chunk = layout.spawnAt(i);
			int e = AreaSpawn.epoch();
			if (e != near.epoch) have = near.collect(e);
			List<MobCategory> use = categories;
			if (have) {
				int m;
				if (near.anyMask == 0) {
					m = 0;
				} else {
					ChunkPos pos = chunk.getPos();
					m = near.chunkMask(pos.x(), pos.z());
				}
				if (m != near.full && (!CHECK || verify(calc, categories, m, chunk.getPos()))) {
					use = byMask[m];
					if (use == null) byMask[m] = use = select(categories, m);
					if (m == 0) skipped++;
					dropped += n - Integer.bitCount(m);
				}
			}
			//#if MC>=26.3
			cache.tickSpawningChunk(chunk, use, state);
			//#else
			//$ cache.tickSpawningChunk(chunk, AreaChunks.spawnTimeDiff(), use, state);
			//#endif
		}
		CHUNKS.add(chunkCount);
		if (skipped != 0) SKIPPED.add(skipped);
		if (dropped != 0) DROPPED.add(dropped);
	}

	/** Самопроверка: у каждой убранной категории ванильная проверка лимита даёт «нет». */
	private static boolean verify(LocalMobCapCalculator calc, List<MobCategory> categories, int mask, ChunkPos pos) {
		for (int i = 0; i < categories.size(); i++) {
			if ((mask & 1 << i) != 0 || !calc.canSpawn(categories.get(i), pos)) continue;
			if (MISMATCHES.incrementAndGet() <= 20) {
				LOG.error("Отсечение спавна: категория {} у чанка {} убрана, а лимит на игрока её пропускает — чанк идёт с полным "
					+ "списком", categories.get(i), pos);
			}
			return false;
		}
		return true;
	}

	/** Хвост строки отчёта тика чанков: средние на тик с прошлого отчёта. Главный поток. */
	static String report(long ticks) {
		double t = Math.max(1, ticks);
		String line = String.format("отсечение спавна: чанков без проверок %.1f из %.1f на тик, убрано проверок категорий %.1f",
			SKIPPED.sumThenReset() / t, CHUNKS.sumThenReset() / t, DROPPED.sumThenReset() / t);
		long bad = MISMATCHES.get();
		return bad == 0 ? line : line + ", расхождений самопроверки " + bad;
	}

	// чистая часть

	/** Середина чанка в блоках по оси, как {@code ChunkPos.getMiddleBlockX}. */
	static double center(int chunk) {
		return (chunk << 4) + 8;
	}

	/** Чанк в досягаемости игрока: та же формула, что у VMP и ванили (центр чанка минус место игрока), граница VMP. */
	static boolean reaches(int chunkX, int chunkZ, double px, double pz) {
		double dx = center(chunkX) - px, dz = center(chunkZ) - pz;
		return dx * dx + dz * dz <= REACH_SQ;
	}

	/** Квадрат расстояния по горизонтали от точки до прямоугольника (0 внутри); не число даёт не число. */
	static double boxDistSq(double minX, double minZ, double maxX, double maxZ, double x, double z) {
		double dx = x < minX ? minX - x : x > maxX ? x - maxX : x - x;
		double dz = z < minZ ? minZ - z : z > maxZ ? z - maxZ : z - z;
		return dx * dx + dz * dz;
	}

	/**
	 * Маска категорий чанка: объединение масок тех из {@code count} игроков, кто достаёт до центра чанка. Игрок без
	 * пропускаемых категорий не проверяется на расстояние; всё пропущено — дальше не смотрим.
	 */
	static int chunkMask(int chunkX, int chunkZ, double[] x, double[] z, int[] mask, int count, int full) {
		int m = 0;
		for (int j = 0; j < count && m != full; j++) {
			if (mask[j] != 0 && reaches(chunkX, chunkZ, x[j], z[j])) m |= mask[j];
		}
		return m;
	}

	/** Подсписок по маске позиций, в прежнем порядке. */
	static <T> List<T> select(List<T> all, int mask) {
		if (mask == 0) return List.of();
		ArrayList<T> out = new ArrayList<>(Integer.bitCount(mask));
		for (int i = 0; i < all.size(); i++) if ((mask & 1 << i) != 0) out.add(all.get(i));
		return List.copyOf(out);
	}
}
