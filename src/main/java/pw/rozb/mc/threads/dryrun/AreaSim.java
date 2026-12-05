package pw.rozb.mc.threads.dryrun;

import java.util.Arrays;

/**
 * Расписание фазы областей одного тика по измеренной стоимости чанков (этап 0, п. 0.5). Чистая Java.
 *
 * <p>Область — квадрат {@code size × size} чанков, номер — {@code floorDiv(чанк, size)} по каждой оси, стоимость —
 * сумма её чанков по категориям варианта. Поток области держит замок 3×3 области, поэтому две области
 * <b>конфликтуют</b>, если номера отличаются не больше чем на 2 по обеим осям, — одновременно они не тикают.
 * Варианты сетки с {@code RADII > 1} — замок шире 3×3: {@code (2r + 1) × (2r + 1)} областей, конфликт при разнице
 * номеров до {@code 2r}. Так моделируется «область мельче при том же запасе замка»: область 4 с замком 5×5 даёт те же
 * 128 блоков, что область 8 с замком 3×3 (2026-11-29).
 *
 * <p>Расписание жадное: свободный поток берёт самую дорогую из ещё не сделанных областей, не конфликтующих с теми, что
 * сейчас выполняются; таких нет — ждёт, пока кто-то закончит. Время фазы — момент окончания последней области.
 * Рядом — две оценки: нижняя граница {@code max(самое дорогое окно 3×3, сумма / потоков)} (области окна 3×3
 * попарно конфликтуют и идут только друг за другом) и «идеал без конфликтов» {@code max(самая дорогая область,
 * сумма / потоков)}.
 */
public final class AreaSim {
	/** Варианты сетки: размер области в чанках и радиус замка в областях (1 — замок 3×3). */
	public static final int[] SIZES = {2, 4, 8, 16, 4, 2, 2};
	public static final int[] RADII = {1, 1, 1, 1, 2, 4, 2};
	public static final int[] THREADS = {2, 3, 4, 6};

	private AreaSim() {
	}

	/** Области одного мира за тик: номера и стоимость по категориям {@code cost[i * COUNT + категория]}. */
	public static final class Areas {
		public final int n;
		public final int[] ax;
		public final int[] az;
		public final long[] cost;
		private final LongLongMap index;

		Areas(int n, int[] ax, int[] az, long[] cost, LongLongMap index) {
			this.n = n;
			this.ax = ax;
			this.az = az;
			this.cost = cost;
			this.index = index;
		}

		/** Стоимость каждой области по маске категорий. */
		public long[] costs(int catMask) {
			long[] out = new long[n];
			for (int i = 0; i < n; i++) {
				long s = 0;
				for (int c = 0; c < DryRunCategory.COUNT; c++) if ((catMask & (1 << c)) != 0) s += cost[i * DryRunCategory.COUNT + c];
				out[i] = s;
			}
			return out;
		}

		/** Номер области в массивах или -1. */
		public int find(int x, int z) {
			long k = key(x, z);
			return index.contains(k) ? (int) index.get(k) : -1;
		}
	}

	static long key(int x, int z) {
		return ((long) x << 32) | (z & 0xFFFFFFFFL);
	}

	/** Сложить чанки в области размера {@code size}. */
	public static Areas build(ChunkCostCodec.Chunks c, int size) {
		if (size < 1) throw new IllegalArgumentException("размер области < 1");
		LongLongMap index = new LongLongMap(Math.max(16, c.n() / Math.max(1, size)));
		int n = 0;
		int[] ax = new int[Math.max(1, c.n())], az = new int[Math.max(1, c.n())];
		long[] cost = new long[Math.max(1, c.n()) * DryRunCategory.COUNT];
		for (int i = 0; i < c.n(); i++) {
			int x = Math.floorDiv(c.x()[i], size), z = Math.floorDiv(c.z()[i], size);
			long k = key(x, z);
			int a;
			if (index.contains(k)) {
				a = (int) index.get(k);
			} else {
				a = n++;
				ax[a] = x;
				az[a] = z;
				index.add(k, a);
			}
			for (int cat = 0; cat < DryRunCategory.COUNT; cat++) {
				cost[a * DryRunCategory.COUNT + cat] += c.nanos(i, cat);
			}
		}
		return new Areas(n, ax, az, cost, index);
	}

	/** Номера областей с ненулевой стоимостью, от дорогих к дешёвым (равные — по номеру, чтобы расчёт повторялся). */
	public static int[] order(Areas a, long[] cost) {
		int m = 0;
		for (int i = 0; i < a.n; i++) if (cost[i] > 0) m++;
		Integer[] o = new Integer[m];
		m = 0;
		for (int i = 0; i < a.n; i++) if (cost[i] > 0) o[m++] = i;
		Arrays.sort(o, (p, q) -> {
			if (cost[p] != cost[q]) return Long.compare(cost[q], cost[p]);
			if (a.ax[p] != a.ax[q]) return Integer.compare(a.ax[p], a.ax[q]);
			return Integer.compare(a.az[p], a.az[q]);
		});
		int[] out = new int[m];
		for (int i = 0; i < m; i++) out[i] = o[i];
		return out;
	}

	public static boolean conflict(int x1, int z1, int x2, int z2) {
		return conflict(x1, z1, x2, z2, 1);
	}

	/** Конфликт при замке радиуса {@code r} областей. */
	public static boolean conflict(int x1, int z1, int x2, int z2, int r) {
		return Math.abs(x1 - x2) <= 2 * r && Math.abs(z1 - z2) <= 2 * r;
	}

	/** Подпись варианта сетки: «8» — область 8 с замком 3×3, «4r2» — область 4 с замком 5×5. */
	public static String label(int si) {
		return RADII[si] == 1 ? String.valueOf(SIZES[si]) : SIZES[si] + "r" + RADII[si];
	}

	/** Запас замка варианта, блоков: от края своей области до края замка. */
	public static int reach(int si) {
		return 16 * SIZES[si] * RADII[si];
	}

	/**
	 * Время фазы при {@code threads} потоках по жадному расписанию. {@code order} — из {@link #order}.
	 */
	public static long makespan(Areas a, long[] cost, int[] order, int threads) {
		return makespan(a, cost, order, threads, 1);
	}

	/** То же при замке радиуса {@code r}. */
	public static long makespan(Areas a, long[] cost, int[] order, int threads, int r) {
		if (threads < 1) throw new IllegalArgumentException("потоков < 1");
		int m = order.length;
		if (m == 0) return 0;
		// ещё не начатые — односвязный список по порядку order (next[m] — голова)
		int[] next = new int[m + 1];
		for (int i = 0; i < m; i++) next[i] = i + 1;
		int head = 0;
		long[] end = new long[threads];
		int[] area = new int[threads];
		boolean[] busy = new boolean[threads];
		int running = 0, left = m;
		long t = 0, finish = 0;
		while (left > 0 || running > 0) {
			// раздать свободным потокам
			for (int slot = 0; slot < threads && left > 0; slot++) {
				if (busy[slot]) continue;
				int prev = -1, cur = head, found = -1;
				while (cur < m) {
					int ar = order[cur];
					boolean ok = true;
					for (int s = 0; s < threads; s++) {
						if (busy[s] && conflict(a.ax[ar], a.az[ar], a.ax[area[s]], a.az[area[s]], r)) {
							ok = false;
							break;
						}
					}
					if (ok) {
						found = cur;
						break;
					}
					prev = cur;
					cur = next[cur];
				}
				if (found < 0) break; // всё оставшееся конфликтует с идущими — ждать
				if (prev < 0) head = next[found];
				else next[prev] = next[found];
				int ar = order[found];
				busy[slot] = true;
				area[slot] = ar;
				end[slot] = t + cost[ar];
				finish = Math.max(finish, end[slot]);
				running++;
				left--;
			}
			if (running == 0) break;
			// дождаться ближайшего окончания
			long tn = Long.MAX_VALUE;
			for (int s = 0; s < threads; s++) if (busy[s] && end[s] < tn) tn = end[s];
			t = tn;
			for (int s = 0; s < threads; s++) {
				if (busy[s] && end[s] == t) {
					busy[s] = false;
					running--;
				}
			}
		}
		return finish;
	}

	/** Самое дорогое окно 3×3 области (сумма стоимостей): нижняя граница фазы при любом числе потоков. */
	public static long maxWindow(Areas a, long[] cost) {
		return maxWindow(a, cost, 1);
	}

	/** Самое дорогое окно {@code (2r + 1) × (2r + 1)}: его области попарно конфликтуют при замке радиуса {@code r}. */
	public static long maxWindow(Areas a, long[] cost, int r) {
		int w = 2 * r + 1;
		LongLongMap c = new LongLongMap(Math.max(16, a.n));
		for (int i = 0; i < a.n; i++) if (cost[i] > 0) c.add(key(a.ax[i], a.az[i]), cost[i]);
		// суммы по w областям вдоль z, начиная с (x, z0)
		LongLongMap h = new LongLongMap(Math.max(16, a.n * w));
		for (int i = 0; i < a.n; i++) {
			if (cost[i] <= 0) continue;
			for (int k = 0; k < w; k++) {
				int z0 = a.az[i] - k;
				long hk = key(a.ax[i], z0);
				if (h.contains(hk)) continue;
				long s = 0;
				for (int d = 0; d < w; d++) s += c.get(key(a.ax[i], z0 + d));
				h.add(hk, s);
			}
		}
		long[] best = {0};
		h.forEach((hk, v) -> {
			int x = (int) (hk >> 32), z0 = (int) hk;
			for (int k = 0; k < w; k++) {
				int x0 = x - k;
				long s = 0;
				for (int d = 0; d < w; d++) s += h.get(key(x0 + d, z0));
				if (s > best[0]) best[0] = s;
			}
		});
		return best[0];
	}

	/** Группа областей, связанных конфликтами по цепочке: число областей и сумма стоимости. */
	public record Group(int count, long cost) {
	}

	/** Самая большая по числу областей группа и самая дорогая группа (связность по конфликту). */
	public record Groups(Group largest, Group costliest, int groups) {
	}

	public static Groups groups(Areas a, long[] cost) {
		return groups(a, cost, 1);
	}

	/** То же при замке радиуса {@code lockRadius}. */
	public static Groups groups(Areas a, long[] cost, int lockRadius) {
		int lr = lockRadius;
		int[] parent = new int[a.n];
		for (int i = 0; i < a.n; i++) parent[i] = i;
		for (int i = 0; i < a.n; i++) {
			if (cost[i] <= 0) continue;
			for (int dx = -2 * lr; dx <= 2 * lr; dx++) {
				for (int dz = -2 * lr; dz <= 2 * lr; dz++) {
					if (dx == 0 && dz == 0) continue;
					int j = a.find(a.ax[i] + dx, a.az[i] + dz);
					if (j < 0 || cost[j] <= 0) continue;
					int ri = root(parent, i), rj = root(parent, j);
					if (ri != rj) parent[ri] = rj;
				}
			}
		}
		int[] cnt = new int[a.n];
		long[] sum = new long[a.n];
		for (int i = 0; i < a.n; i++) {
			if (cost[i] <= 0) continue;
			int r = root(parent, i);
			cnt[r]++;
			sum[r] += cost[i];
		}
		int big = -1, rich = -1, groups = 0;
		for (int i = 0; i < a.n; i++) {
			if (cnt[i] == 0) continue;
			groups++;
			if (big < 0 || cnt[i] > cnt[big] || (cnt[i] == cnt[big] && sum[i] > sum[big])) big = i;
			if (rich < 0 || sum[i] > sum[rich]) rich = i;
		}
		if (big < 0) return new Groups(new Group(0, 0), new Group(0, 0), 0);
		return new Groups(new Group(cnt[big], sum[big]), new Group(cnt[rich], sum[rich]), groups);
	}

	private static int root(int[] p, int i) {
		while (p[i] != i) {
			p[i] = p[p[i]];
			i = p[i];
		}
		return i;
	}
}
