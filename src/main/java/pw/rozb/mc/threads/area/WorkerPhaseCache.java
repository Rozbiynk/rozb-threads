package pw.rozb.mc.threads.area;

import java.util.Arrays;

/**
 * Поточные памятки чанков, границ мира и {@code canSpawnEntitiesInChunk} для {@link AreaPhase.Worker}.
 * Чистая Java, без классов Minecraft. Запись живёт в пределах одной фазы, пока главный поток не трогал мир
 * (сбрасывается при смене {@code pumpSeq} и в конце фазы).
 */
final class WorkerPhaseCache {
	private static final int MEMO = 4;
	private final long[] memoKey = new long[MEMO];
	private final Object[] memoVal = new Object[MEMO];
	private Object memoOwner;
	private int memoSeq;
	/** Кэш чанков (ключ {@code areaChunkCache}); создаётся при первой записи. Только сам поток. */
	private AreaChunkMemo cache;
	/** Кэш границы мира на время фазы (до точки безопасности). Только сам поток. */
	private Object borderLevel;
	private Object borderVal;
	private int borderSeq;
	/** Кэш {@code canSpawnEntitiesInChunk} на время фазы (до точки безопасности). Только сам поток. */
	private Object spawnableLevel;
	private int spawnableSeq;
	private long[] spawnableKeys;
	private int[] spawnableStamps;
	private byte[] spawnableVals;
	private int spawnableGen;

	/** Памятка чанка {@code key} хранилища {@code owner} или {@code null}. Только из работы области. */
	Object chunkMemo(Object owner, long key, int pumpSeq, boolean useCache) {
		if (memoOwner != owner || memoSeq != pumpSeq) return null;
		if (useCache) {
			AreaChunkMemo c = cache;
			return c == null ? null : c.get(key);
		}
		long[] keys = memoKey;
		Object[] vals = memoVal;
		for (int i = 0; i < MEMO; i++) {
			Object v = vals[i];
			if (v != null && keys[i] == key) return v;
		}
		return null;
	}

	/** Запомнить чанк (или {@link AreaChunkMemo#ABSENT}) своего замка 3×3. Только из работы области. */
	void chunkMemo(Object owner, long key, Object chunk, int pumpSeq, boolean useCache) {
		if (memoOwner != owner || memoSeq != pumpSeq) {
			Arrays.fill(memoVal, null);
			if (cache != null) cache.clear();
			memoOwner = owner;
			memoSeq = pumpSeq;
		}
		if (useCache) {
			AreaChunkMemo c = cache;
			if (c == null) cache = c = new AreaChunkMemo();
			c.put(key, chunk);
			return;
		}
		System.arraycopy(memoKey, 0, memoKey, 1, MEMO - 1);
		System.arraycopy(memoVal, 0, memoVal, 1, MEMO - 1);
		memoKey[0] = key;
		memoVal[0] = chunk;
	}

	/** Кэшированный {@code WorldBorder} уровня в текущей фазе или {@code null}. Только из работы области. */
	Object worldBorder(Object level, int pumpSeq) {
		return borderLevel == level && borderSeq == pumpSeq ? borderVal : null;
	}

	/** Запомнить {@code WorldBorder} уровня до точки безопасности или конца фазы. Только из работы области. */
	void worldBorder(Object level, Object border, int pumpSeq) {
		borderLevel = level;
		borderVal = border;
		borderSeq = pumpSeq;
	}

	/**
	 * Кэш {@code ServerLevel.canSpawnEntitiesInChunk}: {@code 0} — промах, {@code 1} — {@code true},
	 * {@code -1} — {@code false}. Только из работы области.
	 */
	int spawnableGet(Object level, long chunkKey, int pumpSeq) {
		if (spawnableLevel != level || spawnableSeq != pumpSeq || spawnableStamps == null) return 0;
		int slot = AreaChunkMemo.slot(chunkKey);
		return spawnableStamps[slot] == spawnableGen && spawnableKeys[slot] == chunkKey ? spawnableVals[slot] : 0;
	}

	/** Запомнить результат {@code canSpawnEntitiesInChunk} до точки безопасности или конца фазы. Только из работы области. */
	void spawnablePut(Object level, long chunkKey, boolean value, int pumpSeq) {
		if (spawnableStamps == null) {
			spawnableKeys = new long[AreaChunkMemo.SIZE];
			spawnableStamps = new int[AreaChunkMemo.SIZE];
			spawnableVals = new byte[AreaChunkMemo.SIZE];
			spawnableGen = 1;
			spawnableLevel = level;
			spawnableSeq = pumpSeq;
		} else if (spawnableLevel != level || spawnableSeq != pumpSeq) {
			if (++spawnableGen == 0) {
				Arrays.fill(spawnableStamps, 0);
				spawnableGen = 1;
			}
			spawnableLevel = level;
			spawnableSeq = pumpSeq;
		}
		int slot = AreaChunkMemo.slot(chunkKey);
		spawnableKeys[slot] = chunkKey;
		spawnableStamps[slot] = spawnableGen;
		spawnableVals[slot] = value ? (byte) 1 : (byte) -1;
	}

	void memoClear() {
		if (memoOwner != null) {
			Arrays.fill(memoVal, null);
			if (cache != null) cache.clear();
			memoOwner = null;
		}
		borderLevel = null;
		borderVal = null;
		spawnableLevel = null;
	}

	long takeCacheHits() {
		AreaChunkMemo c = cache;
		return c == null ? 0 : c.takeHits();
	}

	long takeCacheMisses() {
		AreaChunkMemo c = cache;
		return c == null ? 0 : c.takeMisses();
	}
}
