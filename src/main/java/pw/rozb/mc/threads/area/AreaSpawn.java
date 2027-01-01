package pw.rozb.mc.threads.area;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.biome.MobSpawnSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pw.rozb.mc.threads.ThreadsLog;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Удешевление попытки естественного спавна в потоках областей (этап 2.2). Исход
 * попытки не меняется: каждая из трёх замен отдаёт то же значение, что ванильный код в этом месте, либо уступает ему.
 * Главный поток и все прочие идут ванильным путём.
 *
 * <ul>
 * <li><b>Ближайший игрок.</b> Перед фазой главный поток раскладывает игроков мира по клеткам ({@link NearGrid}); поток
 * области ищет ближайшего среди игроков соседних клеток. Сетка своя, с областями не связана: раскладку в фазе только
 * читают, замок 3×3 ей не нужен, а размер клетки выбран по расстояниям спавна, а не по размеру области. Пригодность
 * игрока (ванильный {@code EntitySelector.NO_SPECTATORS} со вставкой Carpet TIS) и расстояние читаются в момент запроса
 * теми же вызовами, что в переборе. Раскладка не смогла доказать ответ — идёт ванильный перебор.</li>
 * <li><b>Предел категории на игрока</b> ({@code MobCategory.getMaxInstancesPerChunk} в {@code MobCounts.canSpawn}): у
 * Carpet это {@code Math.pow} на каждый вызов. Значения всех категорий главный поток читает настоящим методом (со
 * всеми вставками) перед фазой; в фазе их менять некому.</li>
 * <li><b>Список мобов точки</b> ({@code NaturalSpawner.mobsAt}): ваниль считает его дважды подряд для первой точки
 * стаи — при выборе моба и сразу же при проверке «моб ещё в списке». Второй расчёт берётся из памятки потока.</li>
 * </ul>
 *
 * <p>Снимки годны, пока игроки не двигались по x и z, а настройки не менялись. Вне фазы их пересобирает {@link #begin}.
 * В фазе главный поток работает только в точке безопасности (там исполняются команды и пакеты) — после неё снимки
 * собираются заново ({@link #refresh}); игрока, сдвинутого потоком области, ловит {@link #playerMoved}.
 */
public final class AreaSpawn {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	/**
	 * Клетка 256 блоков, два кольца: ответ доказан для ближайшего игрока ближе 256 блоков с первого обращения и ближе
	 * 512 — со второго. Чанк спавна лежит не дальше 128 блоков по горизонтали от игрока, точка попытки уходит от чанка
	 * ещё на десятки блоков, а по высоте разница бывает больше сотни (игрок над шахтой, ферма мобов): при клетке 128
	 * треть попыток уходила бы на второе кольцо, при клетке 256 — единицы.
	 */
	static final int CELL_SHIFT = 8, RINGS = 2;
	/** Меньше игроков в мире — перебор и так дешёвый. */
	static final int MIN_PLAYERS = 4;

	private static final NearGrid.Source<ServerPlayer> PLAYERS = new NearGrid.Source<>() {
		@Override
		public boolean eligible(ServerPlayer p) {
			return EntitySelector.NO_SPECTATORS.test(p);
		}

		@Override
		public double distSq(ServerPlayer p, double x, double y, double z) {
			return p.distanceToSqr(x, y, z);
		}
	};

	private record Snapshot(ServerLevel level, NearGrid<ServerPlayer> grid) {
	}

	/**
	 * Ячейка потока области ({@link AreaPhase.Worker#spawn}): счётчики, памятка и переиспользуемый буфер
	 * {@link AreaSpawnSkip}. Пишет сам поток; главный стирает памятку только в точке безопасности, когда потоки стоят,
	 * а счётчики читает для отчёта.
	 */
	private static final class Local {
		long byGrid, byScan, memoHits;
		final PosMemo<WeightedList<MobSpawnSettings.SpawnerData>> mobs = new PosMemo<>();
		Object skip;
	}

	/** Снимок игроков на фазу для {@link AreaSpawnSkip}: плоские координаты и строки счётчиков, без поиска в карте. */
	static final class SkipSnapshot {
		final double[] x, z;
		final net.minecraft.world.level.LocalMobCapCalculator.MobCounts[] rows;
		final int count;

		SkipSnapshot(double[] x, double[] z, net.minecraft.world.level.LocalMobCapCalculator.MobCounts[] rows, int count) {
			this.x = x;
			this.z = z;
			this.rows = rows;
			this.count = count;
		}
	}

	// главный поток
	private static final Map<ServerLevel, Snapshot> LAST = new WeakHashMap<>();
	private static long[] cellsBuf = new long[64];
	private static ServerLevel phaseLevel;
	private static boolean phaseSkip;
	private static int skipRowsUsed;

	private static Map<ServerPlayer, net.minecraft.world.level.LocalMobCapCalculator.MobCounts> phasePlayerRows;
	private static long seenGrid, seenScan, seenMemo;

	private static final CopyOnWriteArrayList<Local> LOCALS = new CopyOnWriteArrayList<>();
	private static volatile Snapshot players;
	/** Игроки мира на фазу для отсечения спавна ({@link AreaSpawnSkip}); координаты и строки сняты один раз на фазу. */
	private static volatile SkipSnapshot skipSnap;
	private static double[] skipXBuf = new double[32], skipZBuf = new double[32];
	private static net.minecraft.world.level.LocalMobCapCalculator.MobCounts[] skipRowsBuf =
		new net.minecraft.world.level.LocalMobCapCalculator.MobCounts[32];
	/**
	 * Номер снимка игроков: растёт, когда игроки могли сдвинуться, войти или выйти посреди фазы (точка безопасности,
	 * игрок сдвинут потоком области) и перед каждой фазой. Кто собрал игроков при одном номере, при другом собирает заново.
	 */
	private static final java.util.concurrent.atomic.AtomicInteger EPOCH = new java.util.concurrent.atomic.AtomicInteger();
	private static volatile int[] caps;
	private static boolean capsUsed;
	// главный поток: что уже отмечено в логе как работающее
	private static boolean nearestLogged, capsLogged, memoLogged;

	/** Выход игрока, смена измерения или выгрузка мира. Главный поток. */
	public static void forget(ServerLevel level) {
		LAST.remove(level);
	}

	private AreaSpawn() {
	}

	/** Перед фазой тика чанков со спавном: снимки для потоков областей. Главный поток. */
	public static void begin(ServerLevel level) {
		begin(level, null);
	}

	/** Перед фазой тика чанков со спавном: снимки для потоков областей, включая плоский снимок для {@link AreaSpawnSkip}. */
	public static void begin(ServerLevel level, Map<ServerPlayer, net.minecraft.world.level.LocalMobCapCalculator.MobCounts> rows) {
		begin(level, rows, true);
	}

	static void begin(ServerLevel level, Map<ServerPlayer, net.minecraft.world.level.LocalMobCapCalculator.MobCounts> rows,
			boolean skip) {
		phaseSkip = skip;
		phaseLevel = level;
		phasePlayerRows = rows;
		MobCategory[] categories = MobCategory.values();
		int[] c = new int[categories.length];
		for (MobCategory m : categories) c[m.ordinal()] = m.getMaxInstancesPerChunk();
		caps = c;
		players = snapshot(level);
		List<ServerPlayer> ps = level.players();
		int n = ps.size();
		if (rows != null) {
			for (int i = 0; i < n; i++) {
				rows.computeIfAbsent(ps.get(i), k -> new net.minecraft.world.level.LocalMobCapCalculator.MobCounts());
			}
		}
		if (!skip) {
			skipSnap = null;
			EPOCH.incrementAndGet();
			return;
		}
		if (skipXBuf.length < n) {
			int nc = Math.max(n, skipXBuf.length * 2);
			skipXBuf = new double[nc];
			skipZBuf = new double[nc];
			skipRowsBuf = new net.minecraft.world.level.LocalMobCapCalculator.MobCounts[nc];
		}
		for (int i = 0; i < n; i++) {
			ServerPlayer p = ps.get(i);
			skipXBuf[i] = p.getX();
			skipZBuf[i] = p.getZ();
			skipRowsBuf[i] = rows == null ? null : rows.get(p);
		}
		skipRowsUsed = Math.max(skipRowsUsed, n);
		skipSnap = new SkipSnapshot(skipXBuf, skipZBuf, skipRowsBuf, n);
		EPOCH.incrementAndGet();
	}

	/** Очистить кэши и per-worker локальные ячейки при остановке сервера (явный lifecycle). */
	static void reset() {
		end();
		LAST.clear();
		LOCALS.clear();
		java.util.Arrays.fill(skipRowsBuf, null);
	}

	/** После фазы: снимки больше не годятся. Главный поток. */
	public static void end() {
		phaseLevel = null;
		phasePlayerRows = null;
		players = null;
		caps = null;
		skipSnap = null;
		java.util.Arrays.fill(skipRowsBuf, 0, skipRowsUsed, null);
		skipRowsUsed = 0;
		EPOCH.incrementAndGet();
	}

	/**
	 * Точка безопасности отработала: главный поток исполнял задачи (команды, пакеты игроков), игроки могли сдвинуться,
	 * войти и выйти, правило — смениться. Потоки областей в этот момент стоят.
	 */
	public static void refresh() {
		if (phaseLevel == null) return;
		begin(phaseLevel, phasePlayerRows, phaseSkip);
		// команда могла сменить и то, от чего зависит список мобов точки (биом, блок): памятки потоков стереть
		for (Local l : LOCALS) l.mobs.recall(null, null, 0, 0, 0);
	}

	/** Поток области сдвинул игрока по x или z: раскладка устарела, до конца фазы — ванильный перебор. */
	public static void playerMoved() {
		if (players != null) players = null;
		skipSnap = null;
		EPOCH.incrementAndGet();
	}

	/** Номер снимка игроков ({@link #EPOCH}). Любой поток. */
	static int epoch() {
		return EPOCH.get();
	}

	/** Плоский снимок игроков на эту фазу для {@link AreaSpawnSkip}, или {@code null} вне фазы / после сдвига игрока. */
	static SkipSnapshot skipSnapshot() {
		return skipSnap;
	}

	/** Буфер {@link AreaSpawnSkip} текущего потока области (переиспользуется между областями). */
	static Object skipScratch() {
		AreaPhase.Worker w = AreaPhase.currentWorker();
		return w == null ? null : local(w).skip;
	}

	static void skipScratch(Object scratch) {
		AreaPhase.Worker w = AreaPhase.currentWorker();
		if (w != null) local(w).skip = scratch;
	}

	private static Snapshot snapshot(ServerLevel level) {
		List<ServerPlayer> list = level.players();
		int n = list.size();
		if (n < MIN_PLAYERS) {
			forget(level);
			return null;
		}
		if (cellsBuf.length < n) cellsBuf = new long[n * 2];
		long[] cells = cellsBuf;
		for (int i = 0; i < n; i++) {
			ServerPlayer p = list.get(i);
			double x = p.getX(), z = p.getZ();
			// игрок с NaN в координатах в переборе ведёт себя особо (первый такой остаётся ответом) — тогда без раскладки
			if (!NearGrid.valid(x) || !NearGrid.valid(z) || !Double.isFinite(p.getY())) {
				forget(level);
				return null;
			}
			cells[i] = NearGrid.cell(x, z, CELL_SHIFT);
		}
		Snapshot last = LAST.get(level);
		// игроки те же и стоят в тех же клетках — прежняя раскладка годится (обычный случай: клетку меняют редко)
		if (last != null && last.grid.matches(list, cells)) return last;
		Snapshot s = new Snapshot(level, new NearGrid<>(list, cells, CELL_SHIFT, RINGS));
		LAST.put(level, s);
		return s;
	}

	private static Local local(AreaPhase.Worker w) {
		if (w.spawn instanceof Local l) return l;
		Local l = new Local();
		w.spawn = l;
		LOCALS.add(l);
		return l;
	}

	/**
	 * Ближайший к точке игрок для попытки спавна из потока области — тот же, что вернул бы ванильный
	 * {@code getNearestPlayer(x, y, z, -1.0, false)}, — или {@code null}: «нужен ванильный перебор».
	 */
	public static Player nearest(AreaPhase.Worker w, ServerLevel level, double x, double y, double z) {
		Local l = local(w);
		Snapshot s = players;
		if (s != null && s.level == level) {
			ServerPlayer p = s.grid.nearest(x, y, z, PLAYERS);
			if (p != null) {
				l.byGrid++;
				return p;
			}
		}
		l.byScan++;
		return null;
	}

	/** Пределы категорий на игрока, снятые перед фазой (по {@code ordinal}), или {@code null} вне фазы со спавном. */
	public static int[] caps() {
		int[] c = caps;
		// отметка для отчёта; гонка безвредна — пишется одно и то же
		if (c != null && !capsUsed) capsUsed = true;
		return c;
	}

	/** {@code mobsAt} посчитан при выборе моба: запомнить для проверки той же точки. */
	public static void remember(AreaPhase.Worker w, ServerLevel level, MobCategory category, BlockPos pos,
			WeightedList<MobSpawnSettings.SpawnerData> list) {
		local(w).mobs.remember(level, category, pos.getX(), pos.getY(), pos.getZ(), list);
	}

	/**
	 * Список для проверки «моб в списке точки», если его только что считали для этой же точки, иначе {@code null}.
	 * Памятка одноразовая ({@link PosMemo}): любая проверка её стирает, поэтому после спавна (он возможен только за
	 * проверкой) она не используется, а между записью и чтением поток мир не меняет — там только выбор моба из списка,
	 * проверки расстояния и случайные числа. Проверка без свежей записи невозможна: моб для стаи выбирается раньше неё.
	 */
	public static WeightedList<MobSpawnSettings.SpawnerData> recall(AreaPhase.Worker w, ServerLevel level, MobCategory category,
			BlockPos pos) {
		Local l = local(w);
		WeightedList<MobSpawnSettings.SpawnerData> list = l.mobs.recall(level, category, pos.getX(), pos.getY(), pos.getZ());
		if (list != null) l.memoHits++;
		return list;
	}

	/** Хвост строки отчёта тика чанков: счётчики с прошлого отчёта, в среднем на тик. Главный поток. */
	public static String report(long ticks) {
		long grid = 0, scan = 0, memo = 0;
		for (Local l : LOCALS) {
			grid += l.byGrid;
			scan += l.byScan;
			memo += l.memoHits;
		}
		// по первой отработавшей замене — строка в лог: нет строки — миксин не встал или замена не понадобилась
		if (!nearestLogged && grid > 0) {
			nearestLogged = true;
			ThreadsLog.detail(LOG, "Спавн в потоках областей: ближайший игрок ищется по раскладке (клетка {} блоков, игроков в мире от {})",
				1 << CELL_SHIFT, MIN_PLAYERS);
		}
		if (!capsLogged && capsUsed) {
			capsLogged = true;
			ThreadsLog.detail(LOG, "Спавн в потоках областей: предел категории на игрока берётся из снимка фазы (Carpet)");
		}
		if (!memoLogged && memo > 0) {
			memoLogged = true;
			ThreadsLog.detail(LOG, "Спавн в потоках областей: список мобов для первой точки стаи берётся из памятки");
		}
		double t = Math.max(1, ticks);
		String line = String.format("ближайший игрок для спавна: по раскладке %.1f на тик, перебором %.1f; список мобов из памятки %.1f",
			(grid - seenGrid) / t, (scan - seenScan) / t, (memo - seenMemo) / t);
		seenGrid = grid;
		seenScan = scan;
		seenMemo = memo;
		return line;
	}
}
