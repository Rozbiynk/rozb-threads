package pw.rozb.mc.threads.save;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.save.InvRestoreAsyncWriter.WriteTask;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.Chunk;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.RawEntry;
import pw.rozb.mc.threads.save.InvRestoreMemoryCache.CachedState;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Точечное ускорение сохранения мода {@code invrestore} ({@code NbtCodecDataStorage} из {@code player-data-api}):
 * <ol>
 *     <li>Пропуск неизменённых списков снапшотов при 5-минутном автосейве (в {@code player-data-api} нет dirty-флага).</li>
 *     <li>Префиксный чанковый кэш сжатых NBT-байтов ({@link InvRestoreMemoryCache}, {@link InvRestoreChunkCodec}).</li>
 *     <li>Фоновая потоковая атомарная GZIP-запись ({@link InvRestoreAsyncWriter}).</li>
 * </ol>
 *
 * <p>Порядок блокировок: {@code synchronized (state) -> synchronized (CACHE_LOCK)};
 * {@code PENDING.compute -> synchronized (slot)}; {@code slot.writeLock} снаружи {@code synchronized (slot)}.
 */
public final class InvRestoreCache {
	static final long DEFAULT_MAX_TOTAL_BYTES = InvRestoreMemoryCache.DEFAULT_MAX_TOTAL_BYTES;
	static final long DEFAULT_MAX_PLAYER_BYTES = InvRestoreMemoryCache.DEFAULT_MAX_PLAYER_BYTES;
	static final int CHUNK_RAW_TARGET_BYTES = InvRestoreChunkCodec.CHUNK_RAW_TARGET_BYTES;
	static final int CHUNK_MAX_SNAPSHOTS = InvRestoreChunkCodec.CHUNK_MAX_SNAPSHOTS;
	static final int TINY_TAIL_COMPACT_COUNT = InvRestoreChunkCodec.TINY_TAIL_COMPACT_COUNT;
	static final int TINY_CHUNK_BYTES = InvRestoreChunkCodec.TINY_CHUNK_BYTES;

	private InvRestoreCache() {
	}

	/** Состояние оптимизации для сводки и отладки. */
	public enum Mark {
		OFF,
		ABSENT,
		PENDING,
		APPLIED,
		NOT_APPLIED;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return switch (this) {
				case OFF -> "выключен";
				case ABSENT -> "InvRestore не найден, правки нет";
				case PENDING -> "миксин ещё не проверен";
				case APPLIED -> "миксин применился";
				case NOT_APPLIED -> "миксин не применился";
			};
		}
	}

	/** Неизменяемый снимок счётчиков и текущей занятой памяти кэша с запуска. */
	public record Snapshot(Mark mark, long loads, long skippedClean, long savedAsync, long encodedNew, long reusedTags,
			long ioErrors, long cachedBytes, long evictions) {
		public static final Snapshot NONE = new Snapshot(Mark.OFF, 0, 0, 0, 0, 0, 0, 0, 0);
	}

	/** Итог {@link #tryLoad}: {@code null} означает «передать оригиналу»; обёртка с {@code value == null} — файла нет. */
	public record LoadResult(Object value) {
	}

	/** Привязка к типам и кодекам {@code invrestore} и {@code player-data-api} (подменяется в тестах). */
	interface Binding {
		default boolean requiresServer() {
			return true;
		}
		boolean matchesStorage(Object storage);
		boolean isExpectedData(Object settings);
		int format(Object settings);
		List<?> snapshots(Object settings);
		Object snapshotKey(Object snapshot);
		default boolean shouldCachePlayer(MinecraftServer server, UUID uuid) {
			return isJoining(uuid) || isPlayerOnline(server, uuid);
		}
		Codec<Object> storageCodec(Object storage);
		Codec<Object> snapshotCodec();
		Path fileFor(MinecraftServer server, UUID uuid);
		DynamicOps<Tag> nbtOps(MinecraftServer server);
	}

	private static final ThreadLocal<UUID> JOINING_UUID = new ThreadLocal<>();
	private static final ThreadLocal<Integer> AUTO_SAVE_DEPTH = ThreadLocal.withInitial(() -> 0);

	private static volatile boolean configuredOn;
	private static volatile Mark mark = Mark.ABSENT;
	private static volatile Binding binding;

	private static final AtomicLong LOADS = new AtomicLong();
	private static final AtomicLong SKIPPED_CLEAN = new AtomicLong();
	private static final AtomicLong SAVED_ASYNC = new AtomicLong();
	private static final AtomicLong ENCODED_NEW = new AtomicLong();
	private static final AtomicLong REUSED_TAGS = new AtomicLong();

	public static void configure(boolean enabled, boolean modLoaded) {
		configuredOn = enabled;
		if (!modLoaded) {
			mark = Mark.ABSENT;
		} else if (!enabled) {
			mark = Mark.OFF;
		} else if (mark == Mark.OFF || mark == Mark.ABSENT) {
			mark = Mark.PENDING;
		}
	}

	public static void mixinApplied(boolean ok) {
		mark = ok ? Mark.APPLIED : Mark.NOT_APPLIED;
	}

	public static Mark mark() {
		return mark;
	}

	public static boolean configuredOn() {
		return configuredOn;
	}

	public static boolean active() {
		return configuredOn && mark == Mark.APPLIED && binding != null;
	}

	public static void beginJoin(UUID uuid) {
		if (uuid == null) JOINING_UUID.remove();
		else JOINING_UUID.set(uuid);
	}

	public static void endJoin(UUID uuid) {
		UUID cur = JOINING_UUID.get();
		if (uuid == null || uuid.equals(cur)) JOINING_UUID.remove();
	}

	static boolean isJoining(UUID uuid) {
		return uuid != null && uuid.equals(JOINING_UUID.get());
	}

	public static void beginAutoSave() {
		AUTO_SAVE_DEPTH.set(AUTO_SAVE_DEPTH.get() + 1);
	}

	public static void endAutoSave() {
		int next = AUTO_SAVE_DEPTH.get() - 1;
		if (next <= 0) AUTO_SAVE_DEPTH.remove();
		else AUTO_SAVE_DEPTH.set(next);
	}

	public static boolean inAutoSave() {
		return AUTO_SAVE_DEPTH.get() > 0;
	}

	private static boolean isPlayerOnline(MinecraftServer server, UUID uuid) {
		if (server == null || uuid == null) return false;
		var list = server.getPlayerList();
		return list != null && list.getPlayer(uuid) != null;
	}

	public static boolean initRuntime() {
		if (!configuredOn || mark != Mark.APPLIED) return false;
		if (binding != null) return true;
		try {
			binding = InvRestoreBinding.resolve();
			InvRestoreAsyncWriter.markStarted();
			return true;
		} catch (Exception | LinkageError t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось привязаться к invrestore/player-data-api ({}); "
				+ "сохранение идёт прежним путём", t.toString());
			binding = null;
			mark = Mark.NOT_APPLIED;
			return false;
		}
	}

	public static Snapshot snapshot() {
		return new Snapshot(mark, LOADS.get(), SKIPPED_CLEAN.get(), SAVED_ASYNC.get(), ENCODED_NEW.get(),
			REUSED_TAGS.get(), InvRestoreAsyncWriter.IO_ERRORS.get(), InvRestoreMemoryCache.cachedBytes(),
			InvRestoreMemoryCache.EVICTIONS.get());
	}

	public static void onPlayerRemoved(UUID uuid) {
		InvRestoreMemoryCache.onPlayerRemoved(uuid);
	}

	public static LoadResult tryLoad(Object storage, MinecraftServer server, UUID uuid) {
		if (!active()) return null;
		Binding b = binding;
		if (b == null || (b.requiresServer() && server == null) || uuid == null || !b.matchesStorage(storage)) return null;
		onPlayerRemoved(uuid);
		try {
			InvRestoreAsyncWriter.awaitUuid(uuid);
			Path file = b.fileFor(server, uuid);
			if (!Files.exists(file)) return new LoadResult(null);
			CompoundTag nbt = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
			Tag element = nbt.contains("") ? nbt.get("") : nbt;
			if (element == null) return new LoadResult(null);
			Object decoded = b.storageCodec(storage).decode(b.nbtOps(server), element)
				.result().map(Pair::getFirst).orElse(null);
			if (decoded != null && b.isExpectedData(decoded)) {
				int format = b.format(decoded);
				List<?> snaps = b.snapshots(decoded);
				int size = snaps.size();
				Object lastKey = size == 0 ? null : b.snapshotKey(snaps.get(size - 1));
				Object[] allKeys = collectKeys(b, snaps, size);
				CachedState state = new CachedState(uuid);
				state.savedFormat = format;
				state.savedCount = size;
				state.savedLastKey = lastKey;
				state.savedOnDisk = true;
				if (allKeys != null) {
					state.committedDiskKeys = allKeys;
					state.diskPrefixValid = true;
				}
				InvRestoreMemoryCache.putState(decoded, state);
				LOADS.incrementAndGet();
			}
			return new LoadResult(decoded);
		} catch (Exception t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось загрузить данные для {}, передаём оригиналу ({})",
				uuid, t.toString());
			return null;
		}
	}

	public static Boolean trySave(Object storage, MinecraftServer server, UUID uuid, Object settings) {
		if (!active()) return null;
		Binding b = binding;
		if (b == null || (b.requiresServer() && server == null) || uuid == null || !b.matchesStorage(storage)) return null;
		if (settings == null) {
			InvRestoreAsyncWriter.awaitUuid(uuid);
			InvRestoreMemoryCache.invalidateUuid(uuid);
			return null;
		}
		if (!b.isExpectedData(settings)) return null;
		CachedState stateRef = null;
		try {
			int format = b.format(settings);
			List<?> snaps = b.snapshots(settings);
			CachedState state = InvRestoreMemoryCache.stateFor(uuid, settings);
			stateRef = state;
			boolean cacheAllowed = b.shouldCachePlayer(server, uuid);
			long cacheEpoch = InvRestoreMemoryCache.epochFor(uuid, cacheAllowed);
			WriteTask task = null;
			boolean encodeFailed = false;
			long newlyEncoded = 0L;
			long reused = 0L;
			synchronized (state) {
				int size = snaps.size();
				Object lastKey = size == 0 ? null : b.snapshotKey(snaps.get(size - 1));
				if (state.savedOnDisk && state.savedFormat == format && state.savedCount == size
						&& Objects.equals(state.savedLastKey, lastKey) && (size == 0 || lastKey != null)) {
					SKIPPED_CLEAN.incrementAndGet();
					return Boolean.TRUE;
				}
				List<Chunk> matchedRamChunks = new ArrayList<>();
				int ramMatch = matchRamPrefix(b, state.chunks, snaps, size, matchedRamChunks);
				int diskMatch = matchDiskPrefix(b, state, snaps, size);
				boolean diskTrimmed = state.diskPrefixValid && state.committedDiskKeys != null
					&& diskMatch < state.committedDiskKeys.length;
				if (diskTrimmed) {
					state.diskPrefixValid = false;
					state.diskResetGen = state.savedGeneration + 1;
				}
				boolean usesDisk = !diskTrimmed && state.diskPrefixValid && diskMatch > ramMatch;
				int baseCount = usesDisk ? diskMatch : ramMatch;
				List<Chunk> baseRamChunks = usesDisk ? List.of() : matchedRamChunks;
				reused = baseCount;
				int idx = baseCount;

				List<RawEntry> newTail = new ArrayList<>();
				int tailSkip = baseCount - state.pendingBaseCount;
				if (!state.pendingTail.isEmpty() && state.pendingUsesDisk == usesDisk
						&& tailSkip >= 0 && tailSkip < state.pendingTail.size()) {
					for (int p = tailSkip, pn = state.pendingTail.size(); p < pn; p++) {
						RawEntry pe = state.pendingTail.get(p);
						if (idx >= size || pe.key() == null || !pe.key().equals(b.snapshotKey(snaps.get(idx)))) break;
						newTail.add(pe);
						idx++;
						reused++;
					}
				}
				if (idx < size) {
					DynamicOps<Tag> ops = b.nbtOps(server);
					Codec<Object> snapCodec = b.snapshotCodec();
					ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(2048);
					DataOutputStream rawDos = new DataOutputStream(rawBuf);
					for (int i = idx; i < size; i++) {
						Object snap = snaps.get(i);
						Optional<Tag> encoded = snapCodec.encodeStart(ops, snap).result();
						if (encoded.isEmpty() || !(encoded.get() instanceof CompoundTag ct)) {
							encodeFailed = true;
							break;
						}
						newlyEncoded++;
						rawBuf.reset();
						ct.write(rawDos);
						rawDos.flush();
						newTail.add(new RawEntry(b.snapshotKey(snap), rawBuf.toByteArray()));
					}
				}
				if (!encodeFailed) {
					Object[] allKeys = collectKeys(b, snaps, size);
					long gen = ++state.savedGeneration;
					state.savedFormat = format;
					state.savedCount = size;
					state.savedLastKey = lastKey;
					state.savedOnDisk = true;
					state.pendingUsesDisk = usesDisk;
					state.pendingBaseCount = baseCount;
					state.pendingRamChunks = List.copyOf(baseRamChunks);
					state.pendingTail = List.copyOf(newTail);
					task = new WriteTask(b.fileFor(server, uuid), format, size, usesDisk, baseCount,
						state.pendingRamChunks, state.pendingTail, allKeys, cacheAllowed, cacheEpoch, state, gen);
				}
			}
			if (encodeFailed) {
				InvRestoreAsyncWriter.awaitUuid(uuid);
				InvRestoreMemoryCache.invalidateState(state);
				return null;
			}
			if (newlyEncoded > 0L) ENCODED_NEW.addAndGet(newlyEncoded);
			if (reused > 0L) REUSED_TAGS.addAndGet(reused);
			InvRestoreAsyncWriter.enqueue(uuid, task);
			SAVED_ASYNC.incrementAndGet();
			return Boolean.TRUE;
		} catch (Exception t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось подготовить запись для {}, передаём оригиналу ({})",
				uuid, t.toString());
			InvRestoreAsyncWriter.awaitUuid(uuid);
			if (stateRef != null) InvRestoreMemoryCache.invalidateState(stateRef);
			return null;
		}
	}

	private static Object[] collectKeys(Binding b, List<?> snaps, int size) {
		Object[] allKeys = new Object[size];
		for (int i = 0; i < size; i++) {
			Object key = b.snapshotKey(snaps.get(i));
			if (key == null) return null;
			allKeys[i] = key;
		}
		return allKeys;
	}

	private static int matchRamPrefix(Binding b, List<Chunk> existing, List<?> snaps, int size, List<Chunk> out) {
		int ramMatch = 0;
		if (existing == null || existing.isEmpty()) return 0;
		for (int c = 0, cn = existing.size(); c < cn; c++) {
			Chunk ch = existing.get(c);
			Object[] keys = ch.keys();
			if (ramMatch + keys.length > size) break;
			boolean match = true;
			for (int j = 0; j < keys.length; j++) {
				Object expected = keys[j];
				if (expected == null || !expected.equals(b.snapshotKey(snaps.get(ramMatch + j)))) {
					match = false;
					break;
				}
			}
			if (!match) break;
			out.add(ch);
			ramMatch += keys.length;
		}
		return ramMatch;
	}

	private static int matchDiskPrefix(Binding b, CachedState state, List<?> snaps, int size) {
		if (!state.diskPrefixValid || state.committedDiskKeys == null) return 0;
		Object[] diskKeys = state.committedDiskKeys;
		int limit = Math.min(diskKeys.length, size);
		int diskMatch = 0;
		while (diskMatch < limit && diskKeys[diskMatch] != null
				&& diskKeys[diskMatch].equals(b.snapshotKey(snaps.get(diskMatch)))) {
			diskMatch++;
		}
		return diskMatch;
	}

	static void awaitUuid(UUID uuid) {
		InvRestoreAsyncWriter.awaitUuid(uuid);
	}

	public static void drainAll() {
		InvRestoreAsyncWriter.drainAll();
	}

	public static void flushAndShutdown() {
		InvRestoreAsyncWriter.flushAndShutdown();
	}

	static int pendingCountForTest() {
		return InvRestoreAsyncWriter.pendingCount();
	}

	static int epochCountForTest() {
		return InvRestoreMemoryCache.epochCount();
	}

	static void configureForTest(Binding testBinding, boolean enabled) {
		resetForTest();
		binding = testBinding;
		configuredOn = enabled;
		mark = enabled ? Mark.APPLIED : Mark.OFF;
	}

	static void setLimitsForTest(long maxTotal, long maxPlayer) {
		InvRestoreMemoryCache.setLimits(maxTotal, maxPlayer);
	}

	static void resetForTest() {
		InvRestoreAsyncWriter.reset();
		configuredOn = false;
		mark = Mark.OFF;
		binding = null;
		JOINING_UUID.remove();
		AUTO_SAVE_DEPTH.remove();
		InvRestoreMemoryCache.reset();
		LOADS.set(0);
		SKIPPED_CLEAN.set(0);
		SAVED_ASYNC.set(0);
		ENCODED_NEW.set(0);
		REUSED_TAGS.set(0);
	}
}
