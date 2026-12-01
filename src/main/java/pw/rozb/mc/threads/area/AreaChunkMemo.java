package pw.rozb.mc.threads.area;

/**
 * Кэш чанков потока области (ключ конфига {@code areaChunkCache}): прямой массив 32×32 по младшим битам координат
 * чанка, вместо памятки на 4 записи. Замок 3×3 области 8 чанков — 24×24 чанка, поэтому чанки своего замка в нём не
 * вытесняют друг друга; при другой величине области совпавшая ячейка просто перезаписывается. Без блокировок и
 * аллокаций: массивы — один раз на поток, читает и пишет только сам поток.
 *
 * <p>Срок жизни записей задаёт {@link AreaPhase.Worker}: кэш стирается при смене области, после каждой точки
 * безопасности и в конце области (чтобы выгруженный потом чанк не держался ссылкой из простаивающего потока). Кладутся
 * только готовые чанки своего замка, уже проверенные в этой области, — нарушение замка мимо кэша не пройдёт.
 * Стирание — только занятых ячеек (список занятых), не всего массива. Чистая Java.
 */
final class AreaChunkMemo {
	static final int BITS = 5;
	static final int SIZE = 1 << (2 * BITS);
	private static final int MASK = (1 << BITS) - 1;

	private final long[] keys = new long[SIZE];
	private final Object[] vals = new Object[SIZE];
	/** Номера занятых ячеек: стирание проходит только по ним. */
	private final int[] used = new int[SIZE];
	private int usedN;
	/** Счётчики с последнего {@link #takeHits}/{@link #takeMisses}: отдано из кэша и положено после промаха. */
	private long hits, misses;

	/** Ячейка ключа {@code ChunkPos.pack(x, z)}: младшие 5 бит x и z. */
	static int slot(long key) {
		return ((int) key & MASK) | (((int) (key >>> 32) & MASK) << BITS);
	}

	/** Чанк по ключу или {@code null}. */
	Object get(long key) {
		int i = slot(key);
		Object v = vals[i];
		if (v != null && keys[i] == key) {
			hits++;
			return v;
		}
		return null;
	}

	/** Запомнить чанк (после промаха); {@code null} не кладётся. Совпавшая ячейка перезаписывается. */
	void put(long key, Object chunk) {
		if (chunk == null) return;
		int i = slot(key);
		if (vals[i] == null) used[usedN++] = i;
		keys[i] = key;
		vals[i] = chunk;
		misses++;
	}

	void clear() {
		Object[] v = vals;
		int[] u = used;
		for (int j = 0, n = usedN; j < n; j++) v[u[j]] = null;
		usedN = 0;
	}

	/** Занято ячеек (для тестов). */
	int size() {
		return usedN;
	}

	long takeHits() {
		long h = hits;
		hits = 0;
		return h;
	}

	long takeMisses() {
		long m = misses;
		misses = 0;
		return m;
	}
}
