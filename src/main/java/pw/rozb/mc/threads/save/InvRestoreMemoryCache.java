package pw.rozb.mc.threads.save;

import pw.rozb.mc.threads.save.InvRestoreChunkCodec.Chunk;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.RawEntry;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory кэш сжатых чанков {@link InvRestoreCache} с бюджетом памяти, LRU-вытеснением и глобальной эпохой игрока.
 *
 * <p><b>Порядок блокировок:</b> всегда строго {@code synchronized (state) -> synchronized (CACHE_LOCK)}.
 * Никогда не захватывать {@code synchronized (state)} внутри {@code CACHE_LOCK}.
 */
final class InvRestoreMemoryCache {
	static final long DEFAULT_MAX_TOTAL_BYTES = 32L * 1024L * 1024L;
	static final long DEFAULT_MAX_PLAYER_BYTES = 4L * 1024L * 1024L;

	static final class CachedState {
		final UUID uuid;
		int savedFormat;
		int savedCount;
		Object savedLastKey;
		volatile boolean savedOnDisk;
		volatile long savedGeneration;
		// После публикации список чанков не мутируется — читается без блокировки CACHE_LOCK, меняется только целиком.
		volatile List<Chunk> chunks = List.of();
		// Занято в CACHE_LOCK.
		long cachedBytes;
		// Ниже поля мутируются только под synchronized (state).
		boolean diskPrefixValid;
		Object[] committedDiskKeys;
		long diskResetGen;
		long chunksGeneration;
		boolean pendingUsesDisk;
		int pendingBaseCount;
		List<Chunk> pendingRamChunks = List.of();
		List<RawEntry> pendingTail = List.of();

		CachedState(UUID uuid) {
			this.uuid = uuid;
		}
	}

	/** Слабый ключ по ссылке ({@code ==}): {@code PlayerSnapshotStorage} — record, и при добавлении в список меняется его {@code hashCode}. */
	private static final class WeakIdentityKey extends WeakReference<Object> {
		private final int hash;

		WeakIdentityKey(Object referent, ReferenceQueue<Object> queue) {
			super(referent, queue);
			this.hash = System.identityHashCode(referent);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(Object obj) {
			if (this == obj) return true;
			if (!(obj instanceof WeakIdentityKey other)) return false;
			Object a = get();
			return a != null && a == other.get();
		}
	}

	private static final Object CACHE_LOCK = new Object();
	private static final ReferenceQueue<Object> CACHE_QUEUE = new ReferenceQueue<>();
	private static final Map<WeakIdentityKey, CachedState> CACHE = new HashMap<>();
	private static final LinkedHashMap<UUID, CachedState> BY_UUID_LRU = new LinkedHashMap<>(32, 0.75f, true);
	private static final Map<UUID, Long> PLAYER_EPOCH = new HashMap<>();
	private static long nextEpoch = 1L;
	private static long totalCachedBytes;

	private static volatile long maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
	private static volatile long maxPlayerBytes = DEFAULT_MAX_PLAYER_BYTES;
	static final AtomicLong EVICTIONS = new AtomicLong();

	private InvRestoreMemoryCache() {
	}

	static void setLimits(long maxTotal, long maxPlayer) {
		maxTotalBytes = maxTotal;
		maxPlayerBytes = maxPlayer;
	}

	static long cachedBytes() {
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			return totalCachedBytes;
		}
	}

	static int epochCount() {
		synchronized (CACHE_LOCK) {
			return PLAYER_EPOCH.size();
		}
	}

	static CachedState stateFor(UUID uuid, Object settings) {
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			return CACHE.computeIfAbsent(new WeakIdentityKey(settings, CACHE_QUEUE), ignored -> new CachedState(uuid));
		}
	}

	static void putState(Object settings, CachedState state) {
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			CACHE.put(new WeakIdentityKey(settings, CACHE_QUEUE), state);
		}
	}

	static long epochFor(UUID uuid, boolean cacheAllowed) {
		if (!cacheAllowed) return 0L;
		synchronized (CACHE_LOCK) {
			return PLAYER_EPOCH.computeIfAbsent(uuid, k -> ++nextEpoch);
		}
	}

	static void onPlayerRemoved(UUID uuid) {
		if (uuid == null) return;
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			PLAYER_EPOCH.remove(uuid);
			CachedState old = BY_UUID_LRU.remove(uuid);
			if (old != null) clearStateBytesLocked(old, false);
		}
	}

	/** Двухфазная инвалидация: сбор и очистка байтов под {@code CACHE_LOCK}, затем сброс полей под {@code state}. */
	static void invalidateUuid(UUID uuid) {
		List<CachedState> matching = new ArrayList<>();
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			PLAYER_EPOCH.remove(uuid);
			CachedState old = BY_UUID_LRU.remove(uuid);
			if (old != null) clearStateBytesLocked(old, false);
			for (CachedState st : CACHE.values()) {
				if (uuid.equals(st.uuid)) {
					clearStateBytesLocked(st, false);
					matching.add(st);
				}
			}
		}
		for (CachedState st : matching) {
			invalidateState(st);
		}
	}

	static void invalidateState(CachedState state) {
		synchronized (state) {
			state.savedOnDisk = false;
			state.diskPrefixValid = false;
			state.committedDiskKeys = null;
			state.pendingTail = List.of();
			state.pendingRamChunks = List.of();
			state.diskResetGen = Math.max(state.diskResetGen, state.savedGeneration + 1);
		}
	}

	/** Сохранить сжатые чанки под {@code CACHE_LOCK}. Вызывается строго внутри {@code synchronized (state)}. */
	static void storeCompressedChunks(UUID uuid, CachedState state, long cacheEpoch, List<Chunk> builtAllChunks,
			boolean stopped) {
		synchronized (CACHE_LOCK) {
			Long cur = PLAYER_EPOCH.get(uuid);
			if (stopped || cur == null || cur != cacheEpoch) return;
			expungeCacheLocked();
			totalCachedBytes = Math.max(0L, totalCachedBytes - state.cachedBytes);
			state.cachedBytes = 0L;
			long playerLimit = maxPlayerBytes;
			List<Chunk> kept = new ArrayList<>(builtAllChunks.size());
			long keptBytes = 0L;
			boolean trimmed = false;
			for (int i = 0, cn = builtAllChunks.size(); i < cn; i++) {
				Chunk ch = builtAllChunks.get(i);
				if (keptBytes + ch.deflated().length <= playerLimit) {
					kept.add(ch);
					keptBytes += ch.deflated().length;
				} else {
					trimmed = true;
					break;
				}
			}
			if (trimmed) EVICTIONS.incrementAndGet();
			if (!kept.isEmpty() && keptBytes > 0L) {
				state.chunks = List.copyOf(kept);
				state.cachedBytes = keptBytes;
				totalCachedBytes += keptBytes;
				CachedState prev = BY_UUID_LRU.put(uuid, state);
				if (prev != null && prev != state) {
					clearStateBytesLocked(prev, false);
				}
				enforceTotalBudgetLocked(uuid);
			} else {
				state.chunks = List.of();
				if (BY_UUID_LRU.get(uuid) == state) {
					BY_UUID_LRU.remove(uuid);
				}
			}
		}
	}

	static void reset() {
		maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
		maxPlayerBytes = DEFAULT_MAX_PLAYER_BYTES;
		synchronized (CACHE_LOCK) {
			CACHE.clear();
			BY_UUID_LRU.clear();
			PLAYER_EPOCH.clear();
			nextEpoch = 1L;
			totalCachedBytes = 0L;
			while (CACHE_QUEUE.poll() != null) {
				// дренируем старые WeakReference
			}
		}
		EVICTIONS.set(0);
	}

	private static void expungeCacheLocked() {
		Reference<?> ref;
		while ((ref = CACHE_QUEUE.poll()) != null) {
			CachedState removed = CACHE.remove(ref);
			if (removed != null) {
				if (BY_UUID_LRU.get(removed.uuid) == removed) {
					BY_UUID_LRU.remove(removed.uuid);
				}
				clearStateBytesLocked(removed, false);
			}
		}
	}

	private static void clearStateBytesLocked(CachedState state, boolean countEviction) {
		if (state.cachedBytes > 0L || (state.chunks != null && !state.chunks.isEmpty())) {
			totalCachedBytes = Math.max(0L, totalCachedBytes - state.cachedBytes);
			state.cachedBytes = 0L;
			state.chunks = List.of();
			if (countEviction) EVICTIONS.incrementAndGet();
		}
	}

	private static void enforceTotalBudgetLocked(UUID protectUuid) {
		long limit = maxTotalBytes;
		while (totalCachedBytes > limit && !BY_UUID_LRU.isEmpty()) {
			UUID victimUuid = null;
			CachedState victim = null;
			for (Map.Entry<UUID, CachedState> e : BY_UUID_LRU.entrySet()) {
				if (!e.getKey().equals(protectUuid) || BY_UUID_LRU.size() == 1) {
					victimUuid = e.getKey();
					victim = e.getValue();
					break;
				}
			}
			if (victim == null) break;
			BY_UUID_LRU.remove(victimUuid);
			clearStateBytesLocked(victim, true);
		}
	}
}
