package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.List;

/**
 * Раскладка предметов (игроков) по клеткам для поиска ближайшего к точке — замена полного перебора списка там, где
 * ответ почти всегда рядом (попытка естественного спавна, {@link AreaSpawn}). Чистая Java (fastutil), без классов
 * Minecraft — проверяется юнит-тестами.
 *
 * <p>Клетка — квадрат {@code 2^shift} блоков по x и z. Для каждого кольца {@code r = 1..rings} заранее собран список
 * «клетка → номера предметов, чья клетка не дальше {@code r} по обеим осям», номера идут по возрастанию, то есть в
 * порядке исходного списка. Запрос — одно обращение к карте на кольцо.
 *
 * <p><b>Почему ответ тот же, что у полного перебора.</b> Перебор ({@code EntityGetter.getNearestPlayer} с дальностью
 * меньше нуля) берёт первый по списку подходящий предмет и меняет его только на строго более близкий. Здесь тот же
 * обход идёт по кандидатам кольца в том же порядке. Предмет, не попавший в кандидаты кольца {@code r}, лежит не ближе
 * {@code r + 1} клеток по одной из осей, поэтому разность координат по этой оси по модулю больше {@code r·2^shift}, а
 * посчитанный квадрат расстояния не меньше {@code (r·2^shift)²} (округление монотонно, граница представима точно).
 * Значит, если лучший из кандидатов строго ближе этой границы, никто вне кандидатов его не заменит и раньше него
 * выбран не будет: ответ совпадает с перебором, включая выбор между равноудалёнными. Не ближе границы или кандидатов
 * нет — смотрим следующее кольцо; кончились кольца — {@code null}: «не знаю, нужен полный перебор».
 *
 * <p>Раскладка — снимок клеток на момент сборки: вызывающий отвечает за то, что предметы с тех пор не меняли x и z
 * (иначе снимок надо собрать заново). Пригодность и расстояние берутся в момент запроса ({@link Source}), как в
 * переборе. После сборки объект не меняется, читать его могут несколько потоков.
 */
public final class NearGrid<P> {
	/** Что сетке нужно от предмета; читается в момент запроса. */
	public interface Source<P> {
		boolean eligible(P item);

		/** Квадрат расстояния от предмета до точки — тем же выражением, что у полного перебора. */
		double distSq(P item, double x, double y, double z);
	}

	/** Координаты, с которыми сетка работает: по модулю меньше этого (номер клетки помещается в {@code int}). */
	public static final double MAX_COORD = 1 << 30;

	private final Object[] items;
	private final long[] cells;
	private final int shift;
	private final Long2ObjectOpenHashMap<IntArrayList>[] near;
	private final double[] limitSq;

	/** Годится ли координата для раскладки и запроса; {@code NaN} и бесконечность не годятся. */
	public static boolean valid(double v) {
		return Math.abs(v) < MAX_COORD;
	}

	/** Клетка точки при размере клетки {@code 2^shift}; координаты должны быть {@link #valid}. */
	public static long cell(double x, double z, int shift) {
		return key((int) ((long) Math.floor(x) >> shift), (int) ((long) Math.floor(z) >> shift));
	}

	private static long key(int cx, int cz) {
		return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
	}

	/**
	 * @param list  предметы в порядке полного перебора
	 * @param cells клетка каждого ({@link #cell} с тем же {@code shift}); берутся первые {@code list.size()}
	 * @param rings сколько колец готовить: ответ гарантирован для расстояний меньше {@code rings·2^shift}
	 */
	@SuppressWarnings("unchecked")
	public NearGrid(List<? extends P> list, long[] cells, int shift, int rings) {
		if (shift < 0 || shift > 20 || rings < 1 || rings > 8) throw new IllegalArgumentException("размер клетки или число колец");
		int n = list.size();
		this.items = list.toArray();
		this.cells = java.util.Arrays.copyOf(cells, n);
		this.shift = shift;
		this.near = new Long2ObjectOpenHashMap[rings];
		this.limitSq = new double[rings];
		for (int r = 1; r <= rings; r++) {
			Long2ObjectOpenHashMap<IntArrayList> map = new Long2ObjectOpenHashMap<>();
			// номера добавляются по возрастанию — списки сами выходят в порядке исходного списка
			for (int i = 0; i < n; i++) {
				int cx = (int) (cells[i] >> 32), cz = (int) cells[i];
				for (int dx = -r; dx <= r; dx++) {
					for (int dz = -r; dz <= r; dz++) {
						long k = key(cx + dx, cz + dz);
						IntArrayList l = map.get(k);
						if (l == null) map.put(k, l = new IntArrayList(2));
						l.add(i);
					}
				}
			}
			near[r - 1] = map;
			double limit = (double) r * (1L << shift);
			limitSq[r - 1] = limit * limit;
		}
	}

	public int size() {
		return items.length;
	}

	/** Те же предметы в том же порядке и в тех же клетках — раскладку можно не пересобирать. */
	public boolean matches(List<? extends P> list, long[] cells) {
		int n = list.size();
		if (n != items.length) return false;
		for (int i = 0; i < n; i++) {
			if (list.get(i) != items[i] || cells[i] != this.cells[i]) return false;
		}
		return true;
	}

	/** Расстояние (в квадрате), строго ближе которого ответ кольца {@code ring} (с единицы) совпадает с перебором. */
	public double limitSq(int ring) {
		return limitSq[ring - 1];
	}

	/**
	 * Ближайший подходящий предмет — тот же, что дал бы полный перебор списка, — или {@code null}, если по раскладке
	 * этого не доказать (подходящих рядом нет, ближайший дальше последнего кольца, точка вне сетки). {@code null} не
	 * значит «никого нет»: вызывающий делает полный перебор.
	 */
	@SuppressWarnings("unchecked")
	public P nearest(double x, double y, double z, Source<? super P> src) {
		if (!valid(x) || !valid(z)) return null;
		long cell = cell(x, z, shift);
		int scanned = -1;
		double best = -1.0;
		P result = null;
		for (int r = 0; r < near.length; r++) {
			IntArrayList cand = near[r].get(cell);
			int n = cand == null ? 0 : cand.size();
			// списки колец вложены: та же длина — тот же набор, заново не обходим
			if (n != scanned) {
				scanned = n;
				best = -1.0;
				result = null;
				if (n > 0) {
					int[] idx = cand.elements();
					for (int i = 0; i < n; i++) {
						P item = (P) items[idx[i]];
						if (!src.eligible(item)) continue;
						double d = src.distSq(item, x, y, z);
						if (best == -1.0 || d < best) {
							best = d;
							result = item;
						}
					}
				}
			}
			// NaN в расстоянии сюда не пройдёт: сравнение ложно, дальше — полный перебор
			if (result != null && best < limitSq[r]) return result;
		}
		return null;
	}
}
