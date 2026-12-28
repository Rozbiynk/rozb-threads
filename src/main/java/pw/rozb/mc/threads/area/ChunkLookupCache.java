package pw.rozb.mc.threads.area;

/**
 * Прямой кэш результатов поиска чанков по ключу на один проход обхода сущностей.
 * Сущности в {@code getAllEntities()} или в хэш-порядке секций разбросаны по разным чанкам, поэтому кэш на одну запись
 * часто промахивается. Кэширует и отсутствие чанка ({@link #MISS_NULL}); очищается по списку занятых слотов, чтобы не
 * удерживать ссылки на выгруженные чанки. Не потокобезопасен — по экземпляру на поток или один для главного потока.
 */
final class ChunkLookupCache<T> {
	static final int SIZE = 2048;
	private static final int SHIFT = 53; // 64 - 11
	static final byte EMPTY = 0;
	static final byte HIT = 1;
	static final byte MISS_NULL = 2;

	private final long[] keys = new long[SIZE];
	private final Object[] vals = new Object[SIZE];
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

	/**
	 * Проверить слот для ключа {@code key}: {@link #EMPTY} — промах, {@link #HIT} — значение есть ({@link #valueAt}),
	 * {@link #MISS_NULL} — закэшировано отсутствие ({@code null}).
	 */
	byte probeAt(int slot, long key) {
		byte st = state[slot];
		return st != EMPTY && keys[slot] == key ? st : EMPTY;
	}

	@SuppressWarnings("unchecked")
	T valueAt(int slot) {
		return (T) vals[slot];
	}

	void putAt(int slot, long key, T value) {
		if (state[slot] == EMPTY) used[usedN++] = slot;
		keys[slot] = key;
		vals[slot] = value;
		state[slot] = value != null ? HIT : MISS_NULL;
	}

	void clear() {
		Object[] v = vals;
		byte[] s = state;
		int[] u = used;
		for (int i = 0, n = usedN; i < n; i++) {
			int idx = u[i];
			v[idx] = null;
			s[idx] = EMPTY;
		}
		usedN = 0;
	}

	int usedCount() {
		return usedN;
	}
}
