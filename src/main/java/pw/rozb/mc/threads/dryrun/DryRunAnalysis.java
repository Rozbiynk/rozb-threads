package pw.rozb.mc.threads.dryrun;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;

/**
 * Расчёт сухого прогона по собранным тикам: для каждого мира и тика — областная работа, расписание фазы областей
 * ({@link AreaSim}) для всех размеров области и чисел потоков в двух вариантах (этап 2 и этап 3), оценки и группы;
 * затем медианы и проценты по тикам, топ областей, сверка сумм по чанкам с фазами. Чистая Java; идёт в фоновом
 * потоке после сбора, тики считаются параллельно в небольшом пуле.
 */
public final class DryRunAnalysis {
	public static final int TOP = 10;
	static final int V = DryRunCategory.Variant.values().length;
	static final int S = AreaSim.SIZES.length;
	static final int P = AreaSim.THREADS.length;

	private DryRunAnalysis() {
	}

	/** Распределение по тикам, миллисекунды. */
	public record Stats(double median, double p95, double max, double mean) {
		public static final Stats NONE = new Stats(0, 0, 0, 0);

		static Stats ofNanos(long[] v) {
			if (v.length == 0) return NONE;
			long[] s = v.clone();
			Arrays.sort(s);
			double sum = 0;
			for (long x : s) sum += x;
			return new Stats(s[rank(s.length, 0.5)] / 1e6, s[rank(s.length, 0.95)] / 1e6, s[s.length - 1] / 1e6,
				sum / s.length / 1e6);
		}
	}

	/** Номер элемента процентиля {@code q} в отсортированном массиве длины {@code n} (ближайший ранг). */
	static int rank(int n, double q) {
		return Math.min(n - 1, Math.max(0, (int) Math.ceil(q * n) - 1));
	}

	static double quantile(double[] v, double q) {
		if (v.length == 0) return 0;
		double[] s = v.clone();
		Arrays.sort(s);
		return s[rank(s.length, q)];
	}

	/** Итог одной комбинации «вариант × размер области × потоков». */
	public record Combo(double phaseMedianMs, double phaseP95Ms, double speedupMedian, double speedupTotal,
			double lowerMedianMs, double idealMedianMs, double predictedTickMedianMs, double predictedTickP95Ms) {
	}

	/** Сколько областей активно за тик и как они слипаются в конфликтные группы (по работе этапа 3). */
	public record AreaStats(double activeMedian, double activeP95, double largestGroupMedian, double largestGroupP95,
			double costliestGroupShareMedian, double windowShareMedian, double maxAreaShareMedian) {
	}

	/** Область из топа: номер, центр в блоках, доля в работе этапа 3, мс за тик, разбивка по категориям (мс за тик). */
	public record TopArea(int ax, int az, int centerX, int centerZ, double share, double msPerTick, double[] catMsPerTick) {
	}

	/** Сумма категорий и фаза для сверки. */
	public record Reconcile(DryRunPoint phase, int catMask, double catMeanMs, double phaseMeanMs) {
		public double ratio() {
			return phaseMeanMs == 0 ? 0 : catMeanMs / phaseMeanMs;
		}
	}

	/** Значения по тикам (для JSON и пересчёта). */
	public record PerTick(int[] tick, long[] worldTick, long[][] cats, long[][] phases, long[][] areaWork,
			long[][][][] makespan, int[][] active, int[][] largestGroup) {
	}

	public record WorldResult(String name, int ticks, Stats worldTick, double[] catMeanMs, double[] phaseMeanMs,
			Stats[] areaWork, double[] areaShare, Stats mainEntities, Combo[][][] combos, AreaStats[] areas,
			List<List<TopArea>> top, List<Reconcile> reconcile, PerTick perTick) {
	}

	public record Overhead(double recordsPerTickMedian, double nsPerRecord, double msPerTickEstimate,
			double shareOfMedianTick) {
	}

	public record Result(int ticks, Stats serverTick, Stats connection, Stats sendChunks, Stats worlds,
			List<WorldResult> worldResults, Overhead overhead, long[] pointCalls) {
	}

	/** Мир за один тик: всё, что нужно для итога. */
	private record TickSim(int tick, long worldTick, long[] phases, long[] cats, long[] w, long[][][] span,
			long[][] lower, long[][] ideal, int[] active, int[] largest, long[] costliest, long[] window, long[] maxArea) {
	}

	public static Result run(DryRunSession s, List<String> worldNames, int parallelism, double nsPerRecord) {
		List<DryRunSession.TickRecord> ticks = s.ticks();
		Map<Integer, List<int[]>> byWorld = new LinkedHashMap<>(); // мир → (номер тика в списке, номер мира в тике)
		for (int t = 0; t < ticks.size(); t++) {
			List<DryRunSession.WorldTick> ws = ticks.get(t).worlds();
			for (int j = 0; j < ws.size(); j++) byWorld.computeIfAbsent(ws.get(j).world(), k -> new ArrayList<>()).add(new int[]{t, j});
		}
		ForkJoinPool pool = new ForkJoinPool(Math.max(1, parallelism));
		List<WorldResult> results = new ArrayList<>();
		try {
			for (Map.Entry<Integer, List<int[]>> e : byWorld.entrySet()) {
				int w = e.getKey();
				String name = w < worldNames.size() ? worldNames.get(w) : "мир " + w;
				List<int[]> refs = e.getValue();
				TickSim[] sims;
				try {
					sims = pool.submit(() -> IntStream.range(0, refs.size()).parallel()
						.mapToObj(i -> simulate(ticks.get(refs.get(i)[0]), ticks.get(refs.get(i)[0]).worlds().get(refs.get(i)[1])))
						.toArray(TickSim[]::new)).get();
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException("расчёт прерван", ex);
				} catch (ExecutionException ex) {
					throw new IllegalStateException("ошибка расчёта: " + ex.getCause(), ex.getCause());
				}
				ChunkCostCodec.Builder totals = new ChunkCostCodec.Builder();
				for (int[] r : refs) {
					ChunkCostCodec.Chunks c = ChunkCostCodec.decode(ticks.get(r[0]).worlds().get(r[1]).blob());
					for (int i = 0; i < c.n(); i++) {
						for (int cat = 0; cat < DryRunCategory.COUNT; cat++) {
							long v = c.nanos(i, cat);
							if (v != 0) totals.add(c.x()[i], c.z()[i], cat, v);
						}
					}
				}
				results.add(world(name, sims, totals.build()));
			}
		} finally {
			pool.shutdownNow();
		}
		long[] server = new long[ticks.size()], conn = new long[ticks.size()], send = new long[ticks.size()];
		long[] worlds = new long[ticks.size()], records = new long[ticks.size()];
		for (int t = 0; t < ticks.size(); t++) {
			DryRunSession.TickRecord r = ticks.get(t);
			server[t] = r.serverNanos();
			conn[t] = r.serverPhases()[DryRunPoint.CONNECTION.slot()];
			send[t] = r.serverPhases()[DryRunPoint.SEND_CHUNKS.slot()];
			for (DryRunSession.WorldTick wt : r.worlds()) worlds[t] += wt.phases()[DryRunPoint.WORLD_TICK.slot()];
			records[t] = r.records();
		}
		Stats st = Stats.ofNanos(server);
		double recMedian = Stats.ofNanos(records).median() * 1e6;
		double ms = recMedian * nsPerRecord / 1e6;
		Overhead oh = new Overhead(recMedian, nsPerRecord, ms, st.median() == 0 ? 0 : ms / st.median());
		return new Result(ticks.size(), st, Stats.ofNanos(conn), Stats.ofNanos(send), Stats.ofNanos(worlds), results, oh,
			s.pointCalls());
	}

	/** Один мир за один тик: суммы категорий, областная работа и расписания всех комбинаций. */
	static TickSim simulate(DryRunSession.TickRecord tr, DryRunSession.WorldTick wt) {
		ChunkCostCodec.Chunks c = ChunkCostCodec.decode(wt.blob());
		long[] cats = new long[DryRunCategory.COUNT];
		for (int i = 0; i < c.n(); i++) for (int k = 0; k < DryRunCategory.COUNT; k++) cats[k] += c.nanos(i, k);
		int[] masks = new int[V];
		long[] w = new long[V];
		for (DryRunCategory.Variant v : DryRunCategory.Variant.values()) {
			masks[v.ordinal()] = DryRunCategory.areaMask(v);
			for (int k = 0; k < DryRunCategory.COUNT; k++) if ((masks[v.ordinal()] & (1 << k)) != 0) w[v.ordinal()] += cats[k];
		}
		long[][][] span = new long[V][S][P];
		long[][] lower = new long[V][S], ideal = new long[V][S];
		long[] window = new long[S], maxArea = new long[S], costliest = new long[S];
		int[] active = new int[S], largest = new int[S];
		for (int si = 0; si < S; si++) {
			AreaSim.Areas a = AreaSim.build(c, AreaSim.SIZES[si]);
			int r = AreaSim.RADII[si];
			for (int v = 0; v < V; v++) {
				long[] cost = a.costs(masks[v]);
				int[] ord = AreaSim.order(a, cost);
				for (int pi = 0; pi < P; pi++) span[v][si][pi] = AreaSim.makespan(a, cost, ord, AreaSim.THREADS[pi], r);
				long win = AreaSim.maxWindow(a, cost, r);
				long top = ord.length == 0 ? 0 : cost[ord[0]];
				lower[v][si] = win; // делится на потоки при сводке: max(окно, сумма / потоков)
				ideal[v][si] = top;
				if (v == DryRunCategory.Variant.STAGE3.ordinal()) {
					active[si] = ord.length;
					AreaSim.Groups g = AreaSim.groups(a, cost, r);
					largest[si] = g.largest().count();
					costliest[si] = g.costliest().cost();
					window[si] = win;
					maxArea[si] = top;
				}
			}
		}
		return new TickSim(tr.index(), wt.phases()[DryRunPoint.WORLD_TICK.slot()], wt.phases(), cats, w, span, lower,
			ideal, active, largest, costliest, window, maxArea);
	}

	private static WorldResult world(String name, TickSim[] sims, ChunkCostCodec.Chunks totals) {
		int n = sims.length;
		long[] tick = new long[n];
		long[] main = new long[n];
		long[][] w = new long[V][n];
		double[] catMean = new double[DryRunCategory.COUNT];
		double[] phaseMean = new double[DryRunPoint.WORLD_COUNT];
		long sumTick = 0;
		long[] sumW = new long[V];
		for (int t = 0; t < n; t++) {
			TickSim x = sims[t];
			tick[t] = x.worldTick();
			sumTick += x.worldTick();
			main[t] = x.cats()[DryRunCategory.ENTITY_MAIN.ordinal()];
			for (int v = 0; v < V; v++) {
				w[v][t] = x.w()[v];
				sumW[v] += x.w()[v];
			}
			for (int k = 0; k < DryRunCategory.COUNT; k++) catMean[k] += x.cats()[k] / 1e6 / n;
			for (int k = 0; k < DryRunPoint.WORLD_COUNT; k++) phaseMean[k] += x.phases()[k] / 1e6 / n;
		}
		Stats[] areaWork = new Stats[V];
		double[] areaShare = new double[V];
		for (int v = 0; v < V; v++) {
			areaWork[v] = Stats.ofNanos(w[v]);
			areaShare[v] = sumTick == 0 ? 0 : sumW[v] / (double) sumTick;
		}
		Combo[][][] combos = new Combo[V][S][P];
		for (int v = 0; v < V; v++) {
			for (int si = 0; si < S; si++) {
				for (int pi = 0; pi < P; pi++) {
					int threads = AreaSim.THREADS[pi];
					long[] span = new long[n], low = new long[n], id = new long[n], pred = new long[n];
					List<Double> sp = new ArrayList<>();
					long sumSpan = 0, sumWork = 0;
					for (int t = 0; t < n; t++) {
						TickSim x = sims[t];
						long wv = x.w()[v];
						span[t] = x.span()[v][si][pi];
						low[t] = Math.max(x.lower()[v][si], ceilDiv(wv, threads));
						id[t] = Math.max(x.ideal()[v][si], ceilDiv(wv, threads));
						pred[t] = Math.max(0, x.worldTick() - wv + span[t]);
						if (span[t] > 0) {
							sp.add(wv / (double) span[t]);
							sumSpan += span[t];
							sumWork += wv;
						}
					}
					Stats ss = Stats.ofNanos(span), ps = Stats.ofNanos(pred);
					double[] spa = sp.stream().mapToDouble(Double::doubleValue).toArray();
					combos[v][si][pi] = new Combo(ss.median(), ss.p95(), quantile(spa, 0.5),
						sumSpan == 0 ? 0 : sumWork / (double) sumSpan, Stats.ofNanos(low).median(),
						Stats.ofNanos(id).median(), ps.median(), ps.p95());
				}
			}
		}
		AreaStats[] areas = new AreaStats[S];
		for (int si = 0; si < S; si++) {
			double[] act = new double[n], big = new double[n];
			List<Double> rich = new ArrayList<>(), win = new ArrayList<>(), top = new ArrayList<>();
			for (int t = 0; t < n; t++) {
				TickSim x = sims[t];
				act[t] = x.active()[si];
				big[t] = x.largest()[si];
				long w3 = x.w()[DryRunCategory.Variant.STAGE3.ordinal()];
				if (w3 > 0) {
					rich.add(x.costliest()[si] / (double) w3);
					win.add(x.window()[si] / (double) w3);
					top.add(x.maxArea()[si] / (double) w3);
				}
			}
			areas[si] = new AreaStats(quantile(act, 0.5), quantile(act, 0.95), quantile(big, 0.5), quantile(big, 0.95),
				quantile(toArray(rich), 0.5), quantile(toArray(win), 0.5), quantile(toArray(top), 0.5));
		}
		List<List<TopArea>> tops = new ArrayList<>();
		for (int si = 0; si < S; si++) tops.add(top(totals, AreaSim.SIZES[si], n));
		List<Reconcile> rec = List.of(
			reconcile(DryRunPoint.ENTITIES, mask(DryRunCategory.ENTITY, DryRunCategory.ENTITY_MAIN), catMean, phaseMean),
			reconcile(DryRunPoint.BLOCK_ENTITIES, mask(DryRunCategory.BLOCK_ENTITY), catMean, phaseMean),
			reconcile(DryRunPoint.TICK_CHUNKS, mask(DryRunCategory.CHUNK, DryRunCategory.SPAWN), catMean, phaseMean),
			reconcile(DryRunPoint.BLOCK_TICKS, mask(DryRunCategory.BLOCK_TICK), catMean, phaseMean),
			reconcile(DryRunPoint.FLUID_TICKS, mask(DryRunCategory.FLUID_TICK), catMean, phaseMean),
			reconcile(DryRunPoint.BLOCK_EVENTS, mask(DryRunCategory.BLOCK_EVENT), catMean, phaseMean));
		return new WorldResult(name, n, Stats.ofNanos(tick), catMean, phaseMean, areaWork, areaShare, Stats.ofNanos(main),
			combos, areas, tops, rec, perTick(sims));
	}

	private static PerTick perTick(TickSim[] sims) {
		int n = sims.length;
		int[] idx = new int[n];
		long[] tick = new long[n];
		long[][] cats = new long[DryRunCategory.COUNT][n], phases = new long[DryRunPoint.WORLD_COUNT][n], w = new long[V][n];
		long[][][][] span = new long[V][S][P][n];
		int[][] active = new int[S][n], largest = new int[S][n];
		for (int t = 0; t < n; t++) {
			TickSim x = sims[t];
			idx[t] = x.tick();
			tick[t] = x.worldTick();
			for (int k = 0; k < DryRunCategory.COUNT; k++) cats[k][t] = x.cats()[k];
			for (int k = 0; k < DryRunPoint.WORLD_COUNT; k++) phases[k][t] = x.phases()[k];
			for (int v = 0; v < V; v++) {
				w[v][t] = x.w()[v];
				for (int si = 0; si < S; si++) for (int pi = 0; pi < P; pi++) span[v][si][pi][t] = x.span()[v][si][pi];
			}
			for (int si = 0; si < S; si++) {
				active[si][t] = x.active()[si];
				largest[si][t] = x.largest()[si];
			}
		}
		return new PerTick(idx, tick, cats, phases, w, span, active, largest);
	}

	static int mask(DryRunCategory... cs) {
		int m = 0;
		for (DryRunCategory c : cs) m |= 1 << c.ordinal();
		return m;
	}

	private static Reconcile reconcile(DryRunPoint p, int catMask, double[] catMean, double[] phaseMean) {
		double c = 0;
		for (int k = 0; k < DryRunCategory.COUNT; k++) if ((catMask & (1 << k)) != 0) c += catMean[k];
		return new Reconcile(p, catMask, c, phaseMean[p.slot()]);
	}

	/** Топ областей размера {@code size} по работе этапа 3 за весь сбор. */
	static List<TopArea> top(ChunkCostCodec.Chunks totals, int size, int ticks) {
		AreaSim.Areas a = AreaSim.build(totals, size);
		long[] w3 = a.costs(DryRunCategory.areaMask(DryRunCategory.Variant.STAGE3));
		long all = 0;
		for (long x : w3) all += x;
		int[] ord = AreaSim.order(a, w3);
		List<TopArea> out = new ArrayList<>();
		for (int j = 0; j < Math.min(TOP, ord.length); j++) {
			int i = ord[j];
			double[] cat = new double[DryRunCategory.COUNT];
			for (int k = 0; k < DryRunCategory.COUNT; k++) cat[k] = a.cost[i * DryRunCategory.COUNT + k] / 1e6 / Math.max(1, ticks);
			out.add(new TopArea(a.ax[i], a.az[i], a.ax[i] * size * 16 + size * 8, a.az[i] * size * 16 + size * 8,
				all == 0 ? 0 : w3[i] / (double) all, w3[i] / 1e6 / Math.max(1, ticks), cat));
		}
		out.sort(Comparator.comparingDouble(TopArea::msPerTick).reversed());
		return out;
	}

	private static long ceilDiv(long a, int b) {
		return (a + b - 1) / b;
	}

	private static double[] toArray(List<Double> l) {
		return l.stream().mapToDouble(Double::doubleValue).toArray();
	}

	/**
	 * Цена одной записи (рамки) на этой машине: {@code enter} + {@code exit} пустой работы на отдельном записывающем,
	 * наносекунды. Оценка накладных расходов замера; главный поток сервера не трогает.
	 */
	public static double calibrate() {
		DryRunRecorder r = new DryRunRecorder(System::nanoTime, Runnable::run);
		r.on = true;
		int n = 200_000;
		double best = Double.MAX_VALUE;
		for (int round = 0; round < 5; round++) {
			long t = System.nanoTime();
			for (int i = 0; i < n; i++) r.enter(0, i & 7, i & 1023, (i >> 10) & 255, DryRunPoint.ENTITY).exit();
			best = Math.min(best, (System.nanoTime() - t) / (double) n);
		}
		return best;
	}
}
