package pw.rozb.mc.threads.area;

/**
 * Кэш чанков потока области (ключ конфига {@code areaChunkCache}): прямой массив 64×64 по младшим битам координат
 * чанка, вместо памятки на 4 записи. Вмещает 8×8 областей (при области 8 чанков) без вытеснений, поэтому чанки
 * соседних областей, которые поток берёт подряд в одной фазе, не ищутся в картах C2ME заново. Также кэширует
 * отсутствие чанка ({@link #ABSENT}) для запросов с {@code load = false}. Без блокировок и аллокаций: массивы — один
 * раз на поток, читает и пишет только сам поток.
 *
 * <p>Срок жизни записей задаёт {@link AreaPhase.Worker}: кэш живёт на протяжении одной фазы (между областями не
 * стирается, пока главный поток стоит на барьере и чанки не могут выгружаться), сбрасывается после каждой точки
 * безопасности и в конце фазы (чтобы выгруженный потом чанк не держался ссылкой из простаивающего потока). Проверка
 * замка 3×3 делается до обращения к кэшу — нарушение замка мимо кэша не пройдёт. Стирание — только занятых ячеек
 * (список занятых), не всего массива. Чистая Java.
 */
public final class AreaChunkMemo {
	/** Маркер отсутствующего чанка (для запросов с {@code load = false}, чтобы не пробивать карты C2ME повторно). */
	public static final Object ABSENT = new Object();

	static final int BITS = 6;
	static final int SIZE = 1 << (2 * BITS);
	private static final int MASK = (1 << BITS) - 1;

	private final long[] keys = new long[SIZE];
	private final Object[] vals = new Object[SIZE];
	/** Номера занятых ячеек: стирание проходит только по ним. */
	private final int[] used = new int[SIZE];
	private int usedN;
	/** Счётчики с последнего {@link #takeHits}/{@link #takeMisses}: отдано из кэша и положено после промаха. */
	private long hits, misses;

	/** Ячейка ключа {@code ChunkPos.pack(x, z)}: младшие 6 бит x и z. */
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
