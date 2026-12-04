package pw.rozb.mc.threads.debugreport;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Замер тиков для сводки отладочной отправки: время каждого тика сервера, время фаз за тик (сумма по мирам), число
 * областей фазы сущностей, число сущностей и игроков на конце тика, самая тяжёлая область промежутка. По концу
 * промежутка — {@link #close} с медианами и хвостами. Только главный поток; чистая Java.
 *
 * <p>Время тика, сущности и игроки считаются одинаково с модом и в режиме «только статистика» (события Fabric API на
 * конце тика), поэтому сводки «до» и «после» сравнимы; фазы и области есть только у включённого мода.
 */
public final class TickStats {
	/** Фазы сводки; {@code id} — имя в JSON. */
	public enum Phase {
		/** Фаза областей тика сущностей. */
		ENTITIES("entities"),
		/** Сущности главного потока после барьера фазы сущностей. */
		MAIN("main"),
		/** Фаза трекера сущностей. */
		TRACKER("tracker"),
		/** Фаза чанков по областям: спавн и случайные тики блоков. */
		CHUNKS("chunks");

		public final String id;

		Phase(String id) {
			this.id = id;
		}
	}

	private static final int PHASES = Phase.values().length;

	private long[] mspt = new long[1024];
	private long[][] phase = new long[PHASES][1024];
	private int[] areas = new int[1024];
	private int[] entities = new int[1024];
	private int[] players = new int[1024];
	private int n;
	/** Какие фазы были в промежутке хоть раз: фаза без замеров в сводку не идёт. */
	private final boolean[] seen = new boolean[PHASES];
	/** Была ли в промежутке фаза областей: нет — в сводке {@code areas: null}. */
	private boolean areasSeen;

	// текущий тик
	private final long[] cur = new long[PHASES];
	private int curAreas, curEntities, curPlayers;

	private String hotDim;
	private long hotArea;
	private long hotNanos = -1;

	/** Время фазы в текущем тике (миры складываются). */
	public void phase(Phase p, long nanos) {
		cur[p.ordinal()] += Math.max(0, nanos);
		seen[p.ordinal()] = true;
	}

	/** Области фазы сущностей мира в текущем тике (миры складываются). */
	public void areas(int areaCount) {
		curAreas += Math.max(0, areaCount);
		areasSeen = true;
	}

	/** Сущностей в списках тика (сумма по мирам) и игроков онлайн на конце текущего тика; последний вызов за тик главный. */
	public void counts(int entityCount, int playerCount) {
		curEntities = Math.max(0, entityCount);
		curPlayers = Math.max(0, playerCount);
	}

	/** Самая долгая область прохода фазы: остаётся та, что дольше всех за промежуток. */
	public void hot(String dim, long area, long nanos) {
		if (nanos > hotNanos) {
			hotNanos = nanos;
			hotDim = dim;
			hotArea = area;
		}
	}

	/** Конец тика сервера длиной {@code nanos}. */
	public void tick(long nanos) {
		if (n == mspt.length) grow();
		mspt[n] = Math.max(0, nanos);
		for (int i = 0; i < PHASES; i++) {
			phase[i][n] = cur[i];
			cur[i] = 0;
		}
		areas[n] = curAreas;
		entities[n] = curEntities;
		players[n] = curPlayers;
		curAreas = curEntities = curPlayers = 0;
		n++;
	}

	public int ticks() {
		return n;
	}

	/** Сводка промежутка с концом {@code t} (epoch ms) и обнуление; тиков не было — {@code null}. */
	public DebugBuffer.Summary close(long t) {
		if (n == 0) {
			resetInterval();
			return null;
		}
		long[] s = Arrays.copyOf(mspt, n);
		Arrays.sort(s);
		Map<String, Double> ph = new LinkedHashMap<>();
		for (Phase p : Phase.values()) {
			if (!seen[p.ordinal()]) continue;
			long[] v = Arrays.copyOf(phase[p.ordinal()], n);
			Arrays.sort(v);
			ph.put(p.id, ms(rank(v, 0.5)));
		}
		int[] a = Arrays.copyOf(areas, n), e = Arrays.copyOf(entities, n), pl = Arrays.copyOf(players, n);
		Arrays.sort(a);
		Arrays.sort(e);
		Arrays.sort(pl);
		DebugBuffer.HotArea hot = hotNanos < 0 ? null
			: new DebugBuffer.HotArea(hotDim, (int) (hotArea >> 32), (int) hotArea, ms(hotNanos));
		DebugBuffer.Summary out = new DebugBuffer.Summary(t, n, ms(rank(s, 0.5)), ms(rank(s, 0.95)), ms(rank(s, 0.99)),
			ms(s[n - 1]), ph, areasSeen ? a[(n - 1) / 2] : null, e[(n - 1) / 2], pl[(n - 1) / 2], hot);
		resetInterval();
		return out;
	}

	private void resetInterval() {
		n = 0;
		Arrays.fill(seen, false);
		areasSeen = false;
		hotNanos = -1;
		hotDim = null;
	}

	/** Ближайший ранг: {@code p}-я доля отсортированного массива. */
	static long rank(long[] sorted, double p) {
		int i = (int) Math.ceil(p * sorted.length) - 1;
		return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
	}

	/** Миллисекунды с тремя знаками. */
	static double ms(long nanos) {
		return Math.round(nanos / 1_000.0) / 1_000.0;
	}

	private void grow() {
		int len = mspt.length * 2;
		mspt = Arrays.copyOf(mspt, len);
		for (int i = 0; i < PHASES; i++) phase[i] = Arrays.copyOf(phase[i], len);
		areas = Arrays.copyOf(areas, len);
		entities = Arrays.copyOf(entities, len);
		players = Arrays.copyOf(players, len);
	}
}
