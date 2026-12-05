package pw.rozb.mc.threads.dryrun;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Счётчик «загрузок из тика» сухого прогона (перед этапом 2, п. 1 плана): вызовы {@code ServerChunkCache.getChunk}, которые
 * не попали в быстрый путь (чанк нужного статуса уже готов) и пошли ставить тикет, ждать или вернули {@code null}. На
 * этапе 2 такой вызов с {@code load=true} из потока области — <b>точка безопасности</b>: все области стоят, главный поток
 * грузит чанк. Здесь — только агрегирование (чистая Java); события поставляет {@link SyncLoadProbe}.
 *
 * <p>Пишут события главный поток и (с Async) потоки его пула, поэтому методы {@code synchronized}: событий — единицы и
 * сотни за тик, соперничества почти нет.
 */
public final class SyncLoadStats {
	// ---------- контекст: где в тике случилось ----------
	/** Контексты 0..7 — категории {@link DryRunCategory} (рамка сухого прогона на потоке); дальше — без рамки. */
	public static final int CTX_WORLD = DryRunCategory.COUNT, CTX_TICK_CHUNKS = CTX_WORLD + 1, CTX_TRACKER = CTX_WORLD + 2,
		CTX_CONNECTION = CTX_WORLD + 3, CTX_SERVER = CTX_WORLD + 4, CTX_OUTSIDE = CTX_WORLD + 5, CTX_NESTED = CTX_WORLD + 6,
		CTX_OTHER_THREAD = CTX_WORLD + 7, CTX_COUNT = CTX_WORLD + 8;
	private static final String[] CTX_IDS = {"worldOther", "tickChunksOther", "tracker", "connection", "serverOther",
		"outsideTick", "nested", "otherThread"};
	private static final String[] CTX_RU = {"тик мира вне чанков (управление чанками, погода, рейды)",
		"tickChunks вне чанка (createState, особые спавнеры)", "трекер", "сеть и тик игроков (tickConnection)",
		"тик сервера вне миров (задачи модов, команды)", "вне тика сервера (между тиками)",
		"внутри ожидания другой загрузки (задачи очереди чанков)", "другой поток без рамки (моды)"};

	// ---------- исход ----------
	/** Нет holder или уровень тикета ниже нужного: тикет, {@code runDistanceManagerUpdates}, загрузка. */
	public static final int OUT_TICKET = 0;
	/** holder есть, статус не готов: ожидание в {@code managedBlock} (на главном потоке). */
	public static final int OUT_WAIT = 1;
	/** {@code load=false}, чанка нет: вернулся {@code null} без ожидания. */
	public static final int OUT_NULL = 2;
	/** Поток пула (Async): готового чанка нет, дальше путь Async (задача главному потоку и парковка). */
	public static final int OUT_OFF_MISS = 3;
	public static final int OUT_COUNT = 4;
	private static final String[] OUT_IDS = {"ticket", "wait", "null", "offMiss"};
	private static final String[] OUT_RU = {"тикет и загрузка (holder нет или уровень ниже)", "ожидание готовности (holder есть)",
		"load=false → null", "поток пула: нет готового чанка"};

	// ---------- статус ----------
	public static final int ST_FULL = 0, ST_STRUCTURE_STARTS = 1, ST_OTHER = 2, ST_COUNT = 3;
	private static final String[] ST_IDS = {"full", "structureStarts", "other"};

	// ---------- расстояния (Чебышёв, чанки) ----------
	static final int[] DIST_UPPER = {0, 1, 2, 3, 4, 8, 16, 32, Integer.MAX_VALUE};
	static final String[] DIST_RU = {"0", "1", "2", "3", "4", "5–8", "9–16", "17–32", "больше 32"};
	/** Размеры областей, для которых считается «влезает в замок 3×3». */
	static final int[] LOCK_SIZES = {8, 4};

	// ---------- длительности ----------
	static final long[] DUR_UPPER = {10_000, 100_000, 1_000_000, 10_000_000, 50_000_000, Long.MAX_VALUE};
	static final String[] DUR_RU = {"< 10 мкс", "10–100 мкс", "0,1–1 мс", "1–10 мс", "10–50 мс", "≥ 50 мс"};

	/** Первые столько событий каждой группы получают стек, дальше — каждое {@link #SAMPLE_EVERY}-е. */
	public static final int SAMPLE_FIRST = 200, SAMPLE_EVERY = 20;
	/** Группы отбора стеков: {@code load=true} главного потока, {@code load=false} главного потока, другие потоки. */
	public static final int G_LOAD = 0, G_PROBE = 1, G_OFF = 2, G_COUNT = 3;
	static final int MAX_SAMPLES = 20_000, MAX_DURATIONS = 500_000;

	/** Контексты, которые на этапе 2 уходят в потоки областей: там загрузка с {@code load=true} — точка безопасности. */
	static boolean areaStage2(int ctx) {
		return ctx < DryRunCategory.COUNT && DryRunCategory.of(ctx).stage2();
	}

	public static String ctxId(int ctx) {
		return ctx < DryRunCategory.COUNT ? DryRunCategory.of(ctx).id() : CTX_IDS[ctx - CTX_WORLD];
	}

	public static String ctxRu(int ctx) {
		return ctx < DryRunCategory.COUNT ? DryRunCategory.of(ctx).ru() : CTX_RU[ctx - CTX_WORLD];
	}

	public static String outId(int o) {
		return OUT_IDS[o];
	}

	public static String outRu(int o) {
		return OUT_RU[o];
	}

	public static String statusId(int s) {
		return ST_IDS[s];
	}

	static int distBucket(int d) {
		for (int i = 0; i < DIST_UPPER.length; i++) if (d <= DIST_UPPER[i]) return i;
		return DIST_UPPER.length - 1;
	}

	static int durBucket(long ns) {
		for (int i = 0; i < DUR_UPPER.length; i++) if (ns < DUR_UPPER[i]) return i;
		return DUR_UPPER.length - 1;
	}

	/** Влезает ли запрос в замок 3×3 областей размера {@code size} вокруг области чанка {@code from}. */
	static boolean inLock(int fromX, int fromZ, int toX, int toZ, int size) {
		return Math.abs(Math.floorDiv(fromX, size) - Math.floorDiv(toX, size)) <= 1
			&& Math.abs(Math.floorDiv(fromZ, size) - Math.floorDiv(toZ, size)) <= 1;
	}

	/** Отобранный стек: что за событие и кадры выше {@code getChunk} (простые имена классов, Mojang). */
	public record Sample(boolean main, boolean load, int status, int ctx, int outcome, boolean blocked, long ns, int dist,
			List<String> frames) {
	}

	// ---------- накопители (под замком this) ----------
	/** [load 0/1][контекст][исход]: число, из них с ожиданием, сумма нс, максимум нс. */
	private final long[][][] count = new long[2][CTX_COUNT][OUT_COUNT];
	private final long[][][] blocked = new long[2][CTX_COUNT][OUT_COUNT];
	private final long[][][] nsSum = new long[2][CTX_COUNT][OUT_COUNT];
	private final long[][][] nsMax = new long[2][CTX_COUNT][OUT_COUNT];
	/** [load][статус][исход]. */
	private final long[][][] byStatus = new long[2][ST_COUNT][OUT_COUNT];
	/** {@code load=true}, есть позиция рамки: [контекст][корзина расстояния], [контекст][размер области] — влезает в 3×3. */
	private final long[][] dist = new long[CTX_COUNT][DIST_UPPER.length];
	private final long[][] lockFit = new long[CTX_COUNT][LOCK_SIZES.length];
	private final long[] withPos = new long[CTX_COUNT];
	/** {@code load=true}, главный поток, тикет или ожидание: корзины длительности, [точки безопасности, все]. */
	private final long[][] durHist = new long[2][DUR_UPPER.length];
	private final LongList safetyNs = new LongList();
	private final LongList loadNs = new LongList();
	private final LongList offWaitNs = new LongList();
	/** Ожидания главного потока в {@code managedBlock} очереди чанков вне {@code getChunk} (например {@code getChunkFuture}). */
	private final long[] outsideWaits = new long[CTX_COUNT];
	private final long[] outsideWaitNs = new long[CTX_COUNT];
	private final int[] sampled = new int[G_COUNT];
	private final long[] groupEvents = new long[G_COUNT];
	private final List<Sample> samples = new ArrayList<>();
	private int droppedSamples;

	// за текущий тик
	private int tSafety, tLoadMain, tNullMain, tOffLoad, tOffNoLoad, tWaitMain;
	private long tSafetyNs, tLoadNs;
	// по тикам
	private final IntList pSafety = new IntList(), pLoadMain = new IntList(), pNullMain = new IntList(),
		pOffLoad = new IntList(), pOffNoLoad = new IntList(), pWaitMain = new IntList();
	private final LongList pSafetyNs = new LongList(), pLoadNs = new LongList(), pMainCalls = new LongList(),
		pOffCalls = new LongList();

	/** Брать ли стек для очередного события группы {@code g} (считает события группы). */
	public synchronized boolean wantStack(int g) {
		long n = groupEvents[g]++;
		return n < SAMPLE_FIRST || n % SAMPLE_EVERY == 0;
	}

	/**
	 * Событие. {@code ns} — время от первого признака медленного пути до возврата ({@code -1} — не измерено);
	 * {@code hasPos} — есть рамка с чанком ({@code fromX}, {@code fromZ}), от которого меряется расстояние до запрошенного.
	 */
	public synchronized void event(boolean main, boolean load, int status, int ctx, int outcome, boolean wasBlocked, long ns,
			boolean hasPos, int fromX, int fromZ, int toX, int toZ, List<String> frames) {
		int l = load ? 1 : 0;
		count[l][ctx][outcome]++;
		if (wasBlocked) blocked[l][ctx][outcome]++;
		if (ns > 0) {
			nsSum[l][ctx][outcome] += ns;
			if (ns > nsMax[l][ctx][outcome]) nsMax[l][ctx][outcome] = ns;
		}
		byStatus[l][status][outcome]++;
		int d = -1;
		if (hasPos) d = Math.max(Math.abs(toX - fromX), Math.abs(toZ - fromZ));
		if (load && hasPos) {
			dist[ctx][distBucket(d)]++;
			withPos[ctx]++;
			for (int i = 0; i < LOCK_SIZES.length; i++) if (inLock(fromX, fromZ, toX, toZ, LOCK_SIZES[i])) lockFit[ctx][i]++;
		}
		boolean slow = outcome == OUT_TICKET || outcome == OUT_WAIT;
		boolean safety = main && load && slow && areaStage2(ctx);
		if (main && load && slow && ctx != CTX_NESTED) {
			tLoadMain++;
			if (ns > 0) {
				tLoadNs += ns;
				durHist[1][durBucket(ns)]++;
				if (loadNs.size() < MAX_DURATIONS) loadNs.add(ns);
			}
		}
		if (safety) {
			tSafety++;
			if (ns > 0) {
				tSafetyNs += ns;
				durHist[0][durBucket(ns)]++;
				if (safetyNs.size() < MAX_DURATIONS) safetyNs.add(ns);
			}
		}
		if (main && slow && wasBlocked) tWaitMain++;
		if (main && outcome == OUT_NULL) tNullMain++;
		if (!main && outcome == OUT_OFF_MISS) {
			if (load) tOffLoad++;
			else tOffNoLoad++;
		}
		if (frames != null) {
			if (samples.size() < MAX_SAMPLES) samples.add(new Sample(main, load, status, ctx, outcome, wasBlocked, ns, d, List.copyOf(frames)));
			else droppedSamples++;
		}
	}

	/** Поток пула дождался чанка (задача главному потоку закончилась): сколько ждал. */
	public synchronized void offWait(long ns) {
		if (offWaitNs.size() < MAX_DURATIONS) offWaitNs.add(Math.max(0, ns));
	}

	/** Главный поток ждал очередь чанков вне {@code getChunk}. */
	public synchronized void outsideWait(int ctx, long ns) {
		outsideWaits[ctx]++;
		outsideWaitNs[ctx] += Math.max(0, ns);
	}

	/** Конец тика сервера (главный поток): счётчики тика — в ряды. */
	public synchronized void endTick(long mainCalls, long offCalls) {
		pSafety.add(tSafety);
		pLoadMain.add(tLoadMain);
		pNullMain.add(tNullMain);
		pOffLoad.add(tOffLoad);
		pOffNoLoad.add(tOffNoLoad);
		pWaitMain.add(tWaitMain);
		pSafetyNs.add(tSafetyNs);
		pLoadNs.add(tLoadNs);
		pMainCalls.add(mainCalls);
		pOffCalls.add(offCalls);
		tSafety = tLoadMain = tNullMain = tOffLoad = tOffNoLoad = tWaitMain = 0;
		tSafetyNs = tLoadNs = 0;
	}

	// ---------- итог ----------

	/** Ряд по тикам: среднее, 95%, максимум, доля тиков, где значение больше нуля. */
	public record Series(double mean, double p95, double max, double nonZeroShare) {
		static Series of(long[] v) {
			if (v.length == 0) return new Series(0, 0, 0, 0);
			long[] s = v.clone();
			Arrays.sort(s);
			double sum = 0;
			int nz = 0;
			for (long x : s) {
				sum += x;
				if (x != 0) nz++;
			}
			return new Series(sum / s.length, s[DryRunAnalysis.rank(s.length, 0.95)], s[s.length - 1], (double) nz / s.length);
		}
	}

	/** Длительности, мс: медиана, 95%, 99%, максимум, среднее; число. */
	public record Durations(int n, double median, double p95, double p99, double max, double mean) {
		static Durations of(long[] v) {
			if (v.length == 0) return new Durations(0, 0, 0, 0, 0, 0);
			long[] s = v.clone();
			Arrays.sort(s);
			double sum = 0;
			for (long x : s) sum += x;
			return new Durations(s.length, s[DryRunAnalysis.rank(s.length, 0.5)] / 1e6, s[DryRunAnalysis.rank(s.length, 0.95)] / 1e6,
				s[DryRunAnalysis.rank(s.length, 0.99)] / 1e6, s[s.length - 1] / 1e6, sum / s.length / 1e6);
		}
	}

	/** Строка таблицы «контекст × исход». */
	public record Row(boolean load, int ctx, int outcome, long count, long blocked, double meanMs, double maxMs) {
	}

	/** Источник (агрегат отобранных стеков по ключу): событий в выборке, из них {@code load=true}, с ожиданием, мс. */
	public record Source(String key, int samples, int load, int blocked, double sumMs, String example) {
	}

	public record Result(int ticks, Series safety, Series loadMain, Series nullMain, Series waitMain, Series safetyMs,
			Series loadMs, Series mainCalls, Series offLoad, Series offNoLoad, Series offCalls, Durations safetyDur,
			Durations loadDur, Durations offWaitDur, List<Row> rows, long[][][] byStatus, long[][] dist, long[][] lockFit,
			long[] withPos, long[][] durHist, long[] outsideWaits, long[] outsideWaitNs, long[] groupEvents,
			List<Source> callers, List<Source> stacks, List<Source> safetyCallers, int samples, int droppedSamples) {
		/** Всего событий {@code load} по исходу во всех контекстах. */
		public long total(boolean load, int outcome) {
			long n = 0;
			for (Row r : rows) if (r.load() == load && r.outcome() == outcome) n += r.count();
			return n;
		}
	}

	/** Сколько источников в отчёте. */
	public static final int TOP = 20;

	public synchronized Result result() {
		List<Row> rows = new ArrayList<>();
		for (int l = 1; l >= 0; l--) {
			for (int c = 0; c < CTX_COUNT; c++) {
				for (int o = 0; o < OUT_COUNT; o++) {
					long n = count[l][c][o];
					if (n == 0) continue;
					rows.add(new Row(l == 1, c, o, n, blocked[l][c][o], nsSum[l][c][o] / 1e6 / n, nsMax[l][c][o] / 1e6));
				}
			}
		}
		return new Result(pSafety.size(), Series.of(pSafety.toLongs()), Series.of(pLoadMain.toLongs()),
			Series.of(pNullMain.toLongs()), Series.of(pWaitMain.toLongs()), msSeries(pSafetyNs), msSeries(pLoadNs),
			Series.of(pMainCalls.toArray()), Series.of(pOffLoad.toLongs()), Series.of(pOffNoLoad.toLongs()),
			Series.of(pOffCalls.toArray()), Durations.of(safetyNs.toArray()), Durations.of(loadNs.toArray()),
			Durations.of(offWaitNs.toArray()), rows, deepClone(byStatus), deepClone(dist), deepClone(lockFit), withPos.clone(),
			deepClone(durHist), outsideWaits.clone(), outsideWaitNs.clone(), groupEvents.clone(),
			sources(samples, s -> s.main() || s.outcome() == OUT_OFF_MISS, SyncLoadStats::callerKey),
			sources(samples, s -> true, s -> String.join(" ← ", s.frames().subList(0, Math.min(8, s.frames().size())))),
			sources(samples, s -> s.main() && s.load() && (s.outcome() == OUT_TICKET || s.outcome() == OUT_WAIT) && areaStage2(s.ctx()),
				SyncLoadStats::callerKey),
			samples.size(), droppedSamples);
	}

	private static Series msSeries(LongList ns) {
		Series s = Series.of(ns.toArray());
		return new Series(s.mean() / 1e6, s.p95() / 1e6, s.max() / 1e6, s.nonZeroShare());
	}

	private static long[][][] deepClone(long[][][] a) {
		long[][][] r = new long[a.length][][];
		for (int i = 0; i < a.length; i++) r[i] = deepClone(a[i]);
		return r;
	}

	private static long[][] deepClone(long[][] a) {
		long[][] r = new long[a.length][];
		for (int i = 0; i < a.length; i++) r[i] = a[i].clone();
		return r;
	}

	// ---------- источники ----------

	/**
	 * Классы «обвязки» доступа к чанку: кадр из них — не источник, а путь до {@code getChunk} ({@code Level.getBlockState},
	 * {@code LevelReader.getChunk}, обработчики миксинов в них же).
	 */
	static final Set<String> PLUMBING = Set.of("ServerChunkCache", "ChunkSource", "Level", "ServerLevel", "LevelReader",
		"BlockGetter", "CollisionGetter", "SignalGetter", "BlockAndTintGetter", "LevelAccessor", "LevelHeightAccessor",
		"CommonLevelAccessor", "ServerLevelAccessor", "EntityGetter", "LevelWriter", "WorldGenLevel");

	static String simpleClass(String frame) {
		int dot = frame.lastIndexOf('.');
		return dot < 0 ? frame : frame.substring(0, dot);
	}

	/**
	 * Ключ «кто просит»: первый кадр вне обвязки и через «→» последний кадр обвязки перед ним (как именно пришли к
	 * {@code getChunk}: {@code Level.getBlockState}, {@code LevelReader.getChunk} и т. п.).
	 */
	static String callerKey(Sample s) {
		List<String> f = s.frames();
		String via = null;
		for (String fr : f) {
			if (PLUMBING.contains(simpleClass(fr))) {
				via = fr;
				continue;
			}
			return via == null ? fr : fr + " → " + via;
		}
		return f.isEmpty() ? "?" : "(только обвязка) " + f.get(f.size() - 1);
	}

	private static List<Source> sources(List<Sample> samples, java.util.function.Predicate<Sample> filter,
			java.util.function.Function<Sample, String> key) {
		Map<String, long[]> agg = new HashMap<>();
		Map<String, String> example = new LinkedHashMap<>();
		for (Sample s : samples) {
			if (!filter.test(s)) continue;
			String k = key.apply(s);
			long[] a = agg.computeIfAbsent(k, x -> new long[4]);
			a[0]++;
			if (s.load()) a[1]++;
			if (s.blocked()) a[2]++;
			if (s.ns() > 0) a[3] += s.ns();
			example.putIfAbsent(k, String.join(" ← ", s.frames()));
		}
		List<Source> out = new ArrayList<>();
		agg.forEach((k, a) -> out.add(new Source(k, (int) a[0], (int) a[1], (int) a[2], a[3] / 1e6, example.get(k))));
		out.sort(Comparator.comparingInt(Source::samples).reversed().thenComparing(Source::key));
		return out.size() > TOP ? List.copyOf(out.subList(0, TOP)) : List.copyOf(out);
	}

	// ---------- растущие массивы ----------

	static final class IntList {
		private int[] a = new int[1024];
		private int n;

		void add(int v) {
			if (n == a.length) a = Arrays.copyOf(a, n * 2);
			a[n++] = v;
		}

		int size() {
			return n;
		}

		long[] toLongs() {
			long[] r = new long[n];
			for (int i = 0; i < n; i++) r[i] = a[i];
			return r;
		}
	}

	static final class LongList {
		private long[] a = new long[1024];
		private int n;

		void add(long v) {
			if (n == a.length) a = Arrays.copyOf(a, n * 2);
			a[n++] = v;
		}

		int size() {
			return n;
		}

		long[] toArray() {
			return Arrays.copyOf(a, n);
		}
	}
}
