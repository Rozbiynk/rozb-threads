package pw.rozb.mc.threads.save;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import pw.rozb.mc.threads.RozbThreads;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;

/**
 * Точечное ускорение сохранения мода {@code invrestore} ({@code NbtCodecDataStorage} из {@code player-data-api}):
 * <ol>
 *     <li>Пропуск неизменённых списков снапшотов при 5-минутном автосейве (в {@code player-data-api} нет dirty-флага).</li>
 *     <li>Префиксный чанковый кэш сжатых NBT-байтов ({@code raw deflate} чанками до 64 КиБ / 256 снапшотов) без
 *     сильных ссылок на {@code Snapshot}, {@code ItemStack} или {@code CompoundTag}, с жёстким бюджетом памяти
 *     (32 МиБ на весь кэш и 4 МиБ на игрока), LRU-вытеснением, удержанием префикса при переполнении, очисткой при
 *     выходе игрока и без кэширования оффлайн-просмотров ({@code /invrestore list}).</li>
 *     <li>Фоновая потоковая атомарная GZIP-запись на одном выделенном I/O-потоке со схлопыванием по UUID, барьером перед
 *     {@code load}/удалением и полным сбросом при остановке сервера (без сборки общего {@code CompoundTag} в куче).</li>
 * </ol>
 *
 * <p>Формат файла {@code invrestore.dat} на диске остаётся тем же самым. Compile-time зависимости от
 * {@code invrestore} и {@code player-data-api} нет: привязка строится через reflection один раз при запуске сервера.
 */
public final class InvRestoreCache {
	static final long DEFAULT_MAX_TOTAL_BYTES = 32L * 1024L * 1024L;
	static final long DEFAULT_MAX_PLAYER_BYTES = 4L * 1024L * 1024L;
	static final int CHUNK_RAW_TARGET_BYTES = 64 * 1024;
	static final int CHUNK_MAX_SNAPSHOTS = 256;
	static final int TINY_TAIL_COMPACT_COUNT = 32;
	static final int TINY_CHUNK_BYTES = 2048;
	static final int LOAD_WARM_RAW_BYTES = 512 * 1024;
	private static final int MAX_NBT_DEPTH = 512;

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

	/**
	 * Итог {@link #tryLoad}: {@code null} означает «вызов не наш или сбой — пусть идёт оригинал»;
	 * не-{@code null} обёртка с {@code value == null} означает «файла нет на диске».
	 */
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

	/** Чанк сжатых подряд снапшотов и их неизменяемых ключей ({@code Snapshot.id}); сам {@code Snapshot} в кэш не попадает. */
	private record Chunk(byte[] deflated, Object[] keys) {
	}

	/** Несжатый NBT-байт одного снапшота и его ключ ({@code Snapshot.id}); хвост записи, ещё не попавший в чанк-кэш. */
	private record RawEntry(Object key, byte[] rawBytes) {
	}

	/** Задача фоновой записи: всё, что нужно {@code writeAtomically}, и метаданные для коммита состояния после успеха. */
	private record WriteTask(Path file, int format, int snapshotCount, boolean usesDiskPrefix, int diskPrefixCount,
			List<Chunk> ramChunks, List<RawEntry> rawTail, Object[] allKeys, boolean cacheAllowed, long cacheEpoch,
			CachedState state, long generation) {
	}

	private static final class CachedState {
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

	private static final class PendingSlot {
		WriteTask task;
		boolean scheduled;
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
	private static long totalCachedBytes;

	private static final ConcurrentHashMap<UUID, PendingSlot> PENDING = new ConcurrentHashMap<>();
	private static final Object EXECUTOR_LOCK = new Object();
	private static final ThreadLocal<UUID> JOINING_UUID = new ThreadLocal<>();

	private static volatile long maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
	private static volatile long maxPlayerBytes = DEFAULT_MAX_PLAYER_BYTES;

	private static volatile boolean configuredOn;
	private static volatile Mark mark = Mark.ABSENT;
	private static volatile Binding binding;
	private static volatile ExecutorService executor;
	private static volatile boolean stopped;

	private static final AtomicLong LOADS = new AtomicLong();
	private static final AtomicLong SKIPPED_CLEAN = new AtomicLong();
	private static final AtomicLong SAVED_ASYNC = new AtomicLong();
	private static final AtomicLong ENCODED_NEW = new AtomicLong();
	private static final AtomicLong REUSED_TAGS = new AtomicLong();
	private static final AtomicLong IO_ERRORS = new AtomicLong();
	private static final AtomicLong EVICTIONS = new AtomicLong();

	/** Настройка при старте мода (до {@code SERVER_STARTED}). */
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

	/** Отметка загрузчика миксинов: вшились ли оба перехвата в {@code NbtCodecDataStorage}. */
	public static void mixinApplied(boolean ok) {
		mark = ok ? Mark.APPLIED : Mark.NOT_APPLIED;
	}

	public static Mark mark() {
		return mark;
	}

	public static boolean configuredOn() {
		return configuredOn;
	}

	/** Активна ли оптимизация прямо сейчас (включена в конфиге, миксин применился, привязка проверена). */
	public static boolean active() {
		return configuredOn && mark == Mark.APPLIED && binding != null;
	}

	/** Отметить начало входа игрока на сервер, чтобы {@link #tryLoad} закэшировал его данные. */
	public static void beginJoin(UUID uuid) {
		if (uuid == null) JOINING_UUID.remove();
		else JOINING_UUID.set(uuid);
	}

	/** Снять отметку входа игрока по завершении {@code PlayerList.placeNewPlayer}. */
	public static void endJoin(UUID uuid) {
		UUID cur = JOINING_UUID.get();
		if (uuid == null || uuid.equals(cur)) JOINING_UUID.remove();
	}

	static boolean isJoining(UUID uuid) {
		return uuid != null && uuid.equals(JOINING_UUID.get());
	}

	private static boolean isPlayerOnline(MinecraftServer server, UUID uuid) {
		if (server == null || uuid == null) return false;
		var list = server.getPlayerList();
		return list != null && list.getPlayer(uuid) != null;
	}

	/** Построить reflection-привязку к {@code invrestore} при старте сервера. */
	public static boolean initRuntime() {
		if (!configuredOn || mark != Mark.APPLIED) return false;
		if (binding != null) return true;
		try {
			binding = RuntimeBinding.resolve();
			stopped = false;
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
		long bytes;
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			bytes = totalCachedBytes;
		}
		return new Snapshot(mark, LOADS.get(), SKIPPED_CLEAN.get(), SAVED_ASYNC.get(), ENCODED_NEW.get(),
			REUSED_TAGS.get(), IO_ERRORS.get(), bytes, EVICTIONS.get());
	}

	/** Очистить сжатый кэш снапшотов игрока сразу при его выходе с сервера. */
	public static void onPlayerRemoved(UUID uuid) {
		if (uuid == null) return;
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			PLAYER_EPOCH.merge(uuid, 1L, Long::sum);
			CachedState old = BY_UUID_LRU.remove(uuid);
			if (old != null) clearStateBytesLocked(old, false);
		}
	}

	/**
	 * Перехват {@code NbtCodecDataStorage.load(server, uuid)}.
	 *
	 * @return {@code null}, если вызов нужно отдать оригиналу, или {@link LoadResult} с результатом чтения.
	 */
	public static LoadResult tryLoad(Object storage, MinecraftServer server, UUID uuid) {
		if (!active()) return null;
		Binding b = binding;
		if (b == null || (b.requiresServer() && server == null) || uuid == null || !b.matchesStorage(storage)) return null;
		onPlayerRemoved(uuid);
		try {
			awaitUuid(uuid);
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
				Object[] allKeys = new Object[size];
				for (int i = 0; i < size; i++) {
					Object key = b.snapshotKey(snaps.get(i));
					if (key == null) {
						allKeys = null;
						break;
					}
					allKeys[i] = key;
				}
				boolean cacheAllowed = b.shouldCachePlayer(server, uuid);
				List<Chunk> builtChunks = List.of();
				long bytesSum = 0L;
				if (cacheAllowed && !snaps.isEmpty() && element instanceof CompoundTag root
						&& root.get("snapshots") instanceof ListTag rawList && rawList.size() == size) {
					long playerLimit = maxPlayerBytes;
					List<Chunk> chunks = new ArrayList<>();
					ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(8192);
					DataOutputStream rawDos = new DataOutputStream(rawBuf);
					List<Object> chunkKeys = new ArrayList<>();
					Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
					long warmedRawBytes = 0L;
					try {
						for (int i = 0; i < size; i++) {
							if (warmedRawBytes >= LOAD_WARM_RAW_BYTES) {
								// Прогрев исчерпан: остаток диска допишем при первом сохранении.
								if (!chunkKeys.isEmpty()) {
									byte[] comp = compressRawBuffer(rawBuf, deflater);
									if (bytesSum + comp.length <= playerLimit) {
										chunks.add(new Chunk(comp, chunkKeys.toArray()));
										bytesSum += comp.length;
									}
								}
								break;
							}
							Tag item = rawList.get(i);
							Object key = b.snapshotKey(snaps.get(i));
							if (key == null || !(item instanceof CompoundTag ct)) {
								if (!chunkKeys.isEmpty()) {
									byte[] comp = compressRawBuffer(rawBuf, deflater);
									if (bytesSum + comp.length <= playerLimit) {
										chunks.add(new Chunk(comp, chunkKeys.toArray()));
										bytesSum += comp.length;
									} else {
										EVICTIONS.incrementAndGet();
									}
									rawBuf.reset();
									chunkKeys.clear();
								}
								break;
							}
							ct.write(rawDos);
							chunkKeys.add(key);
							boolean flushChunk = rawBuf.size() >= CHUNK_RAW_TARGET_BYTES
								|| chunkKeys.size() >= CHUNK_MAX_SNAPSHOTS
								|| i == size - 1;
							if (flushChunk) {
								warmedRawBytes += rawBuf.size();
								byte[] comp = compressRawBuffer(rawBuf, deflater);
								rawBuf.reset();
								if (bytesSum + comp.length <= playerLimit) {
									chunks.add(new Chunk(comp, chunkKeys.toArray()));
									bytesSum += comp.length;
									chunkKeys.clear();
								} else {
									chunkKeys.clear();
									EVICTIONS.incrementAndGet();
									break;
								}
							}
						}
					} finally {
						deflater.end();
					}
					if (!chunks.isEmpty() && bytesSum > 0L) {
						builtChunks = List.copyOf(chunks);
					} else {
						bytesSum = 0L;
					}
				}
				CachedState state = new CachedState(uuid);
				state.savedFormat = format;
				state.savedCount = size;
				state.savedLastKey = lastKey;
				state.savedOnDisk = true;
				if (allKeys != null) {
					state.committedDiskKeys = allKeys;
					state.diskPrefixValid = true;
				}
				synchronized (CACHE_LOCK) {
					expungeCacheLocked();
					CACHE.put(new WeakIdentityKey(decoded, CACHE_QUEUE), state);
					if (cacheAllowed && !builtChunks.isEmpty() && bytesSum > 0L) {
						state.chunks = builtChunks;
						state.cachedBytes = bytesSum;
						totalCachedBytes += bytesSum;
						CachedState prev = BY_UUID_LRU.put(uuid, state);
						if (prev != null && prev != state) {
							clearStateBytesLocked(prev, false);
						}
						enforceTotalBudgetLocked(uuid);
					}
				}
				LOADS.incrementAndGet();
			}
			return new LoadResult(decoded);
		} catch (Exception t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось загрузить данные для {}, передаём оригиналу ({})",
				uuid, t.toString());
			return null;
		}
	}

	/**
	 * Перехват {@code NbtCodecDataStorage.save(server, uuid, settings)}.
	 *
	 * @return {@code null}, если вызов нужно отдать оригиналу, или результат сохранения для отмены оригинала.
	 */
	public static Boolean trySave(Object storage, MinecraftServer server, UUID uuid, Object settings) {
		if (!active()) return null;
		Binding b = binding;
		if (b == null || (b.requiresServer() && server == null) || uuid == null || !b.matchesStorage(storage)) return null;
		if (settings == null) {
			// Удаление файла отдаём оригиналу, предварительно дождавшись фоновой записи для этого UUID.
			awaitUuid(uuid);
			onPlayerRemoved(uuid);
			return null;
		}
		if (!b.isExpectedData(settings)) return null;
		try {
			int format = b.format(settings);
			List<?> snaps = b.snapshots(settings);
			CachedState state = stateFor(uuid, settings);
			boolean cacheAllowed = b.shouldCachePlayer(server, uuid);
			long cacheEpoch;
			if (cacheAllowed) {
				synchronized (CACHE_LOCK) {
					cacheEpoch = PLAYER_EPOCH.getOrDefault(uuid, 0L);
				}
			} else {
				cacheEpoch = 0L;
			}
			int size;
			WriteTask task;
			long newlyEncoded = 0L;
			long reused = 0L;
			synchronized (state) {
				size = snaps.size();
				Object lastKey = size == 0 ? null : b.snapshotKey(snaps.get(size - 1));
				if (state.savedOnDisk && state.savedFormat == format && state.savedCount == size
						&& Objects.equals(state.savedLastKey, lastKey) && (size == 0 || lastKey != null)) {
					SKIPPED_CLEAN.incrementAndGet();
					return Boolean.TRUE;
				}
				List<Chunk> existing = state.chunks;
				List<Chunk> matchedRamChunks = new ArrayList<>();
				int ramMatch = 0;
				if (existing != null && !existing.isEmpty()) {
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
						matchedRamChunks.add(ch);
						ramMatch += keys.length;
					}
				}
				int diskMatch = 0;
				if (state.diskPrefixValid && state.committedDiskKeys != null) {
					Object[] diskKeys = state.committedDiskKeys;
					int limit = Math.min(diskKeys.length, size);
					while (diskMatch < limit && diskKeys[diskMatch] != null
							&& diskKeys[diskMatch].equals(b.snapshotKey(snaps.get(diskMatch)))) {
						diskMatch++;
					}
				}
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
							state.savedOnDisk = false;
							return null;
						}
						newlyEncoded++;
						rawBuf.reset();
						ct.write(rawDos);
						rawDos.flush();
						newTail.add(new RawEntry(b.snapshotKey(snap), rawBuf.toByteArray()));
					}
				}

				Object[] allKeys = new Object[size];
				for (int i = 0; i < size; i++) {
					Object key = b.snapshotKey(snaps.get(i));
					if (key == null) {
						allKeys = null;
						break;
					}
					allKeys[i] = key;
				}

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
			if (newlyEncoded > 0L) ENCODED_NEW.addAndGet(newlyEncoded);
			if (reused > 0L) REUSED_TAGS.addAndGet(reused);
			enqueue(uuid, task);
			SAVED_ASYNC.incrementAndGet();
			return Boolean.TRUE;
		} catch (Exception t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось подготовить запись для {}, передаём оригиналу ({})",
				uuid, t.toString());
			return null;
		}
	}

	private static byte[] compressRawBuffer(ByteArrayOutputStream rawBuf, Deflater deflater) throws IOException {
		deflater.reset();
		ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, rawBuf.size() / 4));
		try (DeflaterOutputStream dos = new DeflaterOutputStream(out, deflater, 4096, false)) {
			rawBuf.writeTo(dos);
		}
		return out.toByteArray();
	}

	/** Схлопнуть хвост из 32+ мелких чанков (<2 КиБ) в один сжатый чанк, чтобы частые одиночные сохранения не фрагментировали кэш. */
	private static void compactTinyTail(List<Chunk> chunks) throws IOException {
		int n = chunks.size();
		if (n < TINY_TAIL_COMPACT_COUNT) return;
		int start = n;
		int totalKeys = 0;
		for (int i = n - 1; i >= 0; i--) {
			Chunk ch = chunks.get(i);
			if (ch.deflated().length >= TINY_CHUNK_BYTES) break;
			if (totalKeys + ch.keys().length > CHUNK_MAX_SNAPSHOTS) break;
			start = i;
			totalKeys += ch.keys().length;
		}
		if (n - start < TINY_TAIL_COMPACT_COUNT) return;

		ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(CHUNK_RAW_TARGET_BYTES);
		List<Object> mergedKeys = new ArrayList<>(totalKeys);
		Inflater inflater = new Inflater(true);
		byte[] buf = new byte[8192];
		try {
			for (int i = start; i < n; i++) {
				Chunk ch = chunks.get(i);
				inflateInto(ch.deflated(), inflater, buf, rawBuf);
				mergedKeys.addAll(Arrays.asList(ch.keys()));
			}
		} finally {
			inflater.end();
		}
		Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
		byte[] mergedDeflated;
		try {
			mergedDeflated = compressRawBuffer(rawBuf, deflater);
		} finally {
			deflater.end();
		}
		chunks.subList(start, n).clear();
		chunks.add(new Chunk(mergedDeflated, mergedKeys.toArray()));
	}

	private static void inflateInto(byte[] compressed, Inflater inflater, byte[] buf, java.io.OutputStream out)
			throws IOException {
		inflater.reset();
		inflater.setInput(compressed);
		while (!inflater.finished()) {
			int n;
			try {
				n = inflater.inflate(buf);
			} catch (DataFormatException e) {
				throw new IOException("corrupted compressed snapshot NBT", e);
			}
			if (n > 0) {
				out.write(buf, 0, n);
			} else if (inflater.needsInput() || inflater.needsDictionary()) {
				throw new IOException("truncated compressed snapshot NBT");
			}
		}
	}

	private static CachedState stateFor(UUID uuid, Object settings) {
		synchronized (CACHE_LOCK) {
			expungeCacheLocked();
			return CACHE.computeIfAbsent(new WeakIdentityKey(settings, CACHE_QUEUE), ignored -> new CachedState(uuid));
		}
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

	private static void enqueue(UUID uuid, WriteTask task) {
		if (stopped) {
			awaitUuid(uuid);
			writeSync(uuid, task);
			return;
		}
		ExecutorService ex = executor();
		if (ex == null || stopped) {
			awaitUuid(uuid);
			writeSync(uuid, task);
			return;
		}
		PendingSlot slot = PENDING.computeIfAbsent(uuid, ignored -> new PendingSlot());
		boolean needSubmit;
		synchronized (slot) {
			slot.task = task;
			needSubmit = !slot.scheduled;
			if (needSubmit) slot.scheduled = true;
		}
		if (needSubmit) {
			try {
				ex.execute(() -> drainSlot(uuid, slot));
			} catch (RejectedExecutionException ignored) {
				synchronized (slot) {
					slot.scheduled = false;
					slot.task = null;
					slot.notifyAll();
				}
				awaitUuid(uuid);
				writeSync(uuid, task);
			}
		}
	}

	private static void drainSlot(UUID uuid, PendingSlot slot) {
		boolean cleanExit = false;
		try {
			while (true) {
				WriteTask task;
				synchronized (slot) {
					task = slot.task;
					if (task == null) {
						slot.scheduled = false;
						slot.notifyAll();
						cleanExit = true;
						return;
					}
					slot.task = null;
				}
				writeSync(uuid, task);
			}
		} finally {
			if (!cleanExit) {
				synchronized (slot) {
					slot.scheduled = false;
					slot.task = null;
					slot.notifyAll();
				}
			}
		}
	}

	private static void writeSync(UUID uuid, WriteTask task) {
		List<Chunk> builtAllChunks = null;
		try {
			writeAtomically(task);
			if (task.cacheAllowed() && !task.usesDiskPrefix() && !stopped) {
				builtAllChunks = buildCacheChunks(task);
			}
			synchronized (task.state()) {
				if (task.generation() >= task.state().diskResetGen) {
					if (task.allKeys() != null) {
						task.state().committedDiskKeys = task.allKeys();
						task.state().diskPrefixValid = true;
					} else {
						task.state().committedDiskKeys = null;
						task.state().diskPrefixValid = false;
					}
				}
				if (task.state().savedGeneration == task.generation()) {
					task.state().pendingTail = List.of();
					task.state().pendingRamChunks = List.of();
				}
				if (builtAllChunks != null && task.generation() > task.state().chunksGeneration
						&& task.generation() >= task.state().diskResetGen) {
					task.state().chunksGeneration = task.generation();
					// Строгий порядок захвата: state -> CACHE_LOCK.
					synchronized (CACHE_LOCK) {
						if (!stopped && task.cacheEpoch() == PLAYER_EPOCH.getOrDefault(uuid, 0L)) {
							expungeCacheLocked();
							totalCachedBytes = Math.max(0L, totalCachedBytes - task.state().cachedBytes);
							task.state().cachedBytes = 0L;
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
								task.state().chunks = List.copyOf(kept);
								task.state().cachedBytes = keptBytes;
								totalCachedBytes += keptBytes;
								CachedState prev = BY_UUID_LRU.put(uuid, task.state());
								if (prev != null && prev != task.state()) {
									clearStateBytesLocked(prev, false);
								}
								enforceTotalBudgetLocked(uuid);
							} else {
								task.state().chunks = List.of();
								if (BY_UUID_LRU.get(uuid) == task.state()) {
									BY_UUID_LRU.remove(uuid);
								}
							}
						}
					}
				}
			}
		} catch (Exception t) {
			IO_ERRORS.incrementAndGet();
			RozbThreads.LOG.error("Кэш InvRestore: ошибка записи {} для {}: {}", task.file(), uuid, t.toString());
			synchronized (task.state()) {
				task.state().diskPrefixValid = false;
				task.state().diskResetGen = Math.max(task.state().diskResetGen, task.generation() + 1);
				task.state().pendingTail = List.of();
				task.state().pendingRamChunks = List.of();
				if (task.state().savedGeneration == task.generation()) {
					task.state().savedOnDisk = false;
				}
			}
		} catch (Error err) {
			IO_ERRORS.incrementAndGet();
			synchronized (task.state()) {
				task.state().diskPrefixValid = false;
				task.state().diskResetGen = Math.max(task.state().diskResetGen, task.generation() + 1);
				task.state().pendingTail = List.of();
				task.state().pendingRamChunks = List.of();
				if (task.state().savedGeneration == task.generation()) {
					task.state().savedOnDisk = false;
				}
			}
			RozbThreads.LOG.error("Кэш InvRestore: критическая ошибка записи {} для {}", task.file(), uuid, err);
			throw err;
		}
	}

	/** Собрать чанк-кэш сжатых снапшотов на фоновом потоке (сжатие не должно попадать на main-поток). */
	private static List<Chunk> buildCacheChunks(WriteTask task) throws IOException {
		List<Chunk> chunks = new ArrayList<>();
		List<Object> chunkKeys = new ArrayList<>();
		ByteArrayOutputStream rawBuf = new ByteArrayOutputStream(CHUNK_RAW_TARGET_BYTES);
		DataOutputStream rawDos = new DataOutputStream(rawBuf);
		Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
		boolean hadUncached = false;
		try {
			for (Chunk ch : task.ramChunks()) {
				chunks.add(ch);
			}
			for (RawEntry e : task.rawTail()) {
				if (e.key() == null) {
					if (!chunkKeys.isEmpty()) {
						byte[] comp = compressRawBuffer(rawBuf, deflater);
						chunks.add(new Chunk(comp, chunkKeys.toArray()));
						chunkKeys.clear();
						rawBuf.reset();
					}
					hadUncached = true;
					break;
				}
				rawDos.write(e.rawBytes());
				chunkKeys.add(e.key());
				boolean flushChunk = rawBuf.size() >= CHUNK_RAW_TARGET_BYTES
					|| chunkKeys.size() >= CHUNK_MAX_SNAPSHOTS;
				if (flushChunk) {
					byte[] comp = compressRawBuffer(rawBuf, deflater);
					rawBuf.reset();
					chunks.add(new Chunk(comp, chunkKeys.toArray()));
					chunkKeys.clear();
				}
			}
			if (!hadUncached && !chunkKeys.isEmpty()) {
				byte[] comp = compressRawBuffer(rawBuf, deflater);
				rawBuf.reset();
				chunks.add(new Chunk(comp, chunkKeys.toArray()));
				chunkKeys.clear();
			}
		} finally {
			deflater.end();
		}
		if (!hadUncached) {
			compactTinyTail(chunks);
		}
		return chunks;
	}

	/** Потоковая запись root-CompoundTag в GZIP-файл напрямую из сжатых чанков без аллокации NBT-дерева в куче. */
	private static void writeAtomically(WriteTask task) throws IOException {
		Path file = task.file();
		int format = task.format();
		int snapshotCount = task.snapshotCount();
		Path parent = file.getParent();
		if (parent != null) Files.createDirectories(parent);
		Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
		Inflater inflater = new Inflater(true);
		byte[] buf = new byte[8192];
		try {
			try (DataOutputStream dos = new DataOutputStream(
					new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(tmp), 16384), 8192))) {
				dos.writeByte(Tag.TAG_COMPOUND);
				dos.writeUTF("");
				dos.writeByte(Tag.TAG_INT);
				dos.writeUTF("format_version");
				dos.writeInt(format);
				dos.writeByte(Tag.TAG_LIST);
				dos.writeUTF("snapshots");
				dos.writeByte(snapshotCount == 0 ? Tag.TAG_END : Tag.TAG_COMPOUND);
				dos.writeInt(snapshotCount);
				if (task.usesDiskPrefix()) {
					if (!copyNbtSnapshotsPrefix(task.file(), task.diskPrefixCount(), dos)) {
						throw new IOException("snapshots list not found in " + task.file());
					}
				} else {
					for (Chunk ch : task.ramChunks()) {
						inflateInto(ch.deflated(), inflater, buf, dos);
					}
				}
				for (RawEntry e : task.rawTail()) {
					dos.write(e.rawBytes());
				}
				dos.writeByte(Tag.TAG_END);
			}
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException ignored) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
			inflater.end();
			try {
				Files.deleteIfExists(tmp);
			} catch (IOException ignored) {
			}
		}
	}

	/**
	 * Скопировать префикс списка {@code snapshots} из уже записанного файла в новый поток без разбора NBT в куче.
	 *
	 * @return {@code false}, если файл не подошёл (нет списка {@code snapshots} нужного размера).
	 */
	static boolean copyNbtSnapshotsPrefix(Path sourceFile, int expectedCount, DataOutputStream out) throws IOException {
		byte[] buf = new byte[8192];
		try (DataInputStream in = new DataInputStream(
				new BufferedInputStream(new GZIPInputStream(Files.newInputStream(sourceFile), 16384), 16384))) {
			byte rootType = in.readByte();
			if (rootType != Tag.TAG_COMPOUND) return false;
			int rootNameLen = in.readUnsignedShort();
			skipExact(in, buf, rootNameLen);
			return findAndCopySnapshots(in, expectedCount, out, buf, true);
		}
	}

	private static boolean findAndCopySnapshots(DataInputStream in, int expectedCount, DataOutputStream out, byte[] buf,
			boolean allowEmptyWrapper) throws IOException {
		while (true) {
			byte type = in.readByte();
			if (type == Tag.TAG_END) return false;
			String name = in.readUTF();
			if (type == Tag.TAG_COMPOUND && name.isEmpty() && allowEmptyWrapper) {
				if (findAndCopySnapshots(in, expectedCount, out, buf, false)) return true;
			} else if (type == Tag.TAG_LIST && "snapshots".equals(name)) {
				byte elemType = in.readByte();
				int listSize = in.readInt();
				if (listSize < expectedCount || (expectedCount != 0 && elemType != Tag.TAG_COMPOUND)) return false;
				for (int i = 0; i < expectedCount; i++) {
					copyTagPayload(Tag.TAG_COMPOUND, in, out, buf, 0);
				}
				return true;
			} else {
				skipTagPayload(type, in, buf, 0);
			}
		}
	}

	private static void copyTagPayload(byte type, DataInputStream in, DataOutputStream out, byte[] buf, int depth)
			throws IOException {
		if (depth > MAX_NBT_DEPTH) throw new IOException("NBT nesting too deep");
		switch (type) {
			case Tag.TAG_BYTE -> out.writeByte(in.readByte());
			case Tag.TAG_SHORT -> out.writeShort(in.readShort());
			case Tag.TAG_INT -> out.writeInt(in.readInt());
			case Tag.TAG_LONG -> out.writeLong(in.readLong());
			case Tag.TAG_FLOAT -> out.writeFloat(in.readFloat());
			case Tag.TAG_DOUBLE -> out.writeDouble(in.readDouble());
			case Tag.TAG_BYTE_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad byte array length");
				out.writeInt(len);
				copyExact(in, out, buf, len);
			}
			case Tag.TAG_STRING -> {
				int len = in.readUnsignedShort();
				if (len * 4L > Integer.MAX_VALUE) throw new IOException("bad string length");
				out.writeShort(len);
				copyExact(in, out, buf, len);
			}
			case Tag.TAG_LIST -> {
				byte elemType = in.readByte();
				int listSize = in.readInt();
				if (listSize < 0 || listSize * 4L > Integer.MAX_VALUE) throw new IOException("bad list size");
				out.writeByte(elemType);
				out.writeInt(listSize);
				for (int i = 0; i < listSize; i++) {
					copyTagPayload(elemType, in, out, buf, depth + 1);
				}
			}
			case Tag.TAG_COMPOUND -> {
				while (true) {
					byte memberType = in.readByte();
					if (memberType == Tag.TAG_END) break;
					out.writeByte(memberType);
					int nameLen = in.readUnsignedShort();
					if (nameLen * 4L > Integer.MAX_VALUE) throw new IOException("bad name length");
					out.writeShort(nameLen);
					copyExact(in, out, buf, nameLen);
					copyTagPayload(memberType, in, out, buf, depth + 1);
				}
				out.writeByte(Tag.TAG_END);
			}
			case Tag.TAG_INT_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad int array length");
				out.writeInt(len);
				copyExact(in, out, buf, len * 4);
			}
			case Tag.TAG_LONG_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 8L > Integer.MAX_VALUE) throw new IOException("bad long array length");
				out.writeInt(len);
				copyExact(in, out, buf, len * 8);
			}
			default -> throw new IOException("unknown NBT tag type " + type);
		}
	}

	private static void skipTagPayload(byte type, DataInputStream in, byte[] buf, int depth) throws IOException {
		if (depth > MAX_NBT_DEPTH) throw new IOException("NBT nesting too deep");
		switch (type) {
			case Tag.TAG_BYTE -> in.readByte();
			case Tag.TAG_SHORT -> in.readShort();
			case Tag.TAG_INT -> in.readInt();
			case Tag.TAG_LONG -> in.readLong();
			case Tag.TAG_FLOAT -> in.readFloat();
			case Tag.TAG_DOUBLE -> in.readDouble();
			case Tag.TAG_BYTE_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad byte array length");
				skipExact(in, buf, len);
			}
			case Tag.TAG_STRING -> {
				int len = in.readUnsignedShort();
				if (len * 4L > Integer.MAX_VALUE) throw new IOException("bad string length");
				skipExact(in, buf, len);
			}
			case Tag.TAG_LIST -> {
				byte elemType = in.readByte();
				int listSize = in.readInt();
				if (listSize < 0 || listSize * 4L > Integer.MAX_VALUE) throw new IOException("bad list size");
				for (int i = 0; i < listSize; i++) {
					skipTagPayload(elemType, in, buf, depth + 1);
				}
			}
			case Tag.TAG_COMPOUND -> {
				while (true) {
					byte memberType = in.readByte();
					if (memberType == Tag.TAG_END) break;
					int nameLen = in.readUnsignedShort();
					if (nameLen * 4L > Integer.MAX_VALUE) throw new IOException("bad name length");
					skipExact(in, buf, nameLen);
					skipTagPayload(memberType, in, buf, depth + 1);
				}
			}
			case Tag.TAG_INT_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 4L > Integer.MAX_VALUE) throw new IOException("bad int array length");
				skipExact(in, buf, len * 4);
			}
			case Tag.TAG_LONG_ARRAY -> {
				int len = in.readInt();
				if (len < 0 || len * 8L > Integer.MAX_VALUE) throw new IOException("bad long array length");
				skipExact(in, buf, len * 8);
			}
			default -> throw new IOException("unknown NBT tag type " + type);
		}
	}

	private static void copyExact(DataInputStream in, DataOutputStream out, byte[] buf, int count) throws IOException {
		int left = count;
		while (left > 0) {
			int n = in.read(buf, 0, Math.min(buf.length, left));
			if (n < 0) throw new EOFException("unexpected end of NBT stream");
			out.write(buf, 0, n);
			left -= n;
		}
	}

	private static void skipExact(DataInputStream in, byte[] buf, int count) throws IOException {
		int left = count;
		while (left > 0) {
			int n = in.read(buf, 0, Math.min(buf.length, left));
			if (n < 0) throw new EOFException("unexpected end of NBT stream");
			left -= n;
		}
	}

	private static ExecutorService executor() {
		ExecutorService ex = executor;
		if (ex != null) return ex;
		synchronized (EXECUTOR_LOCK) {
			if (executor == null && !stopped) {
				executor = Executors.newSingleThreadExecutor(r -> {
					Thread t = new Thread(r, "rozb-threads-invrestore-io");
					t.setDaemon(true);
					return t;
				});
			}
			return executor;
		}
	}

	/** Дождаться завершения отложенной записи по данному UUID (если она есть). */
	static void awaitUuid(UUID uuid) {
		PendingSlot slot = PENDING.get(uuid);
		if (slot == null) return;
		synchronized (slot) {
			while (slot.scheduled || slot.task != null) {
				try {
					slot.wait();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
	}

	/** Дописать все отложенные файлы и остановить фоновый поток (при остановке сервера). */
	public static void flushAndShutdown() {
		stopped = true;
		ExecutorService ex;
		synchronized (EXECUTOR_LOCK) {
			ex = executor;
			executor = null;
		}
		if (ex != null) {
			ex.shutdown();
			try {
				if (!ex.awaitTermination(30, TimeUnit.SECONDS)) {
					RozbThreads.LOG.warn("Кэш InvRestore: фоновая запись не завершилась за 30 с, дописываем остаток синхронно");
					ex.shutdownNow();
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		for (Map.Entry<UUID, PendingSlot> e : PENDING.entrySet()) {
			PendingSlot slot = e.getValue();
			WriteTask task;
			synchronized (slot) {
				task = slot.task;
				slot.task = null;
				slot.scheduled = false;
				slot.notifyAll();
			}
			if (task != null) {
				writeSync(e.getKey(), task);
			}
		}
	}

	/** Для тестов: подключить тестовую привязку и включить/выключить оптимизацию. */
	static void configureForTest(Binding testBinding, boolean enabled) {
		resetForTest();
		binding = testBinding;
		configuredOn = enabled;
		mark = enabled ? Mark.APPLIED : Mark.OFF;
	}

	/** Для тестов: переопределить лимиты памяти кэша. */
	static void setLimitsForTest(long maxTotal, long maxPlayer) {
		maxTotalBytes = maxTotal;
		maxPlayerBytes = maxPlayer;
	}

	/** Для тестов: полный сброс состояния и остановка фонового потока. */
	static void resetForTest() {
		flushAndShutdown();
		stopped = false;
		configuredOn = false;
		mark = Mark.OFF;
		binding = null;
		maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
		maxPlayerBytes = DEFAULT_MAX_PLAYER_BYTES;
		JOINING_UUID.remove();
		synchronized (CACHE_LOCK) {
			CACHE.clear();
			BY_UUID_LRU.clear();
			PLAYER_EPOCH.clear();
			totalCachedBytes = 0L;
			while (CACHE_QUEUE.poll() != null) {
				// дренируем старые WeakReference
			}
		}
		PENDING.clear();
		LOADS.set(0);
		SKIPPED_CLEAN.set(0);
		SAVED_ASYNC.set(0);
		ENCODED_NEW.set(0);
		REUSED_TAGS.set(0);
		IO_ERRORS.set(0);
		EVICTIONS.set(0);
	}

	private static final class RuntimeBinding implements Binding {
		private final Object targetStorage;
		private final Class<?> dataClass;
		private final MethodHandle formatGetter;
		private final MethodHandle snapshotsGetter;
		private final MethodHandle snapshotIdGetter;
		private final MethodHandle storageCodecGetter;
		private final Codec<Object> snapshotCodec;
		private final MethodHandle pathGetter;

		private RuntimeBinding(Object targetStorage, Class<?> dataClass, MethodHandle formatGetter,
				MethodHandle snapshotsGetter, MethodHandle snapshotIdGetter, MethodHandle storageCodecGetter,
				Codec<Object> snapshotCodec, MethodHandle pathGetter) {
			this.targetStorage = targetStorage;
			this.dataClass = dataClass;
			this.formatGetter = formatGetter;
			this.snapshotsGetter = snapshotsGetter;
			this.snapshotIdGetter = snapshotIdGetter;
			this.storageCodecGetter = storageCodecGetter;
			this.snapshotCodec = snapshotCodec;
			this.pathGetter = pathGetter;
		}

		@SuppressWarnings("unchecked")
		static RuntimeBinding resolve() throws ReflectiveOperationException {
			Class<?> invRestoreCls = Class.forName("io.github.misode.invrestore.InvRestore");
			Field storageField = invRestoreCls.getField("PLAYER_DATA_STORAGE");
			Object storage = storageField.get(null);
			if (storage == null) throw new IllegalStateException("InvRestore.PLAYER_DATA_STORAGE is null");

			Class<?> dataCls = Class.forName("io.github.misode.invrestore.data.PlayerSnapshotStorage");
			if (!dataCls.isRecord()) throw new IllegalStateException("PlayerSnapshotStorage is not a record");
			RecordComponent[] comps = dataCls.getRecordComponents();
			if (comps == null || comps.length != 2
					|| !comps[0].getName().equals("format") || comps[0].getType() != int.class
					|| !comps[1].getName().equals("snapshots") || !List.class.isAssignableFrom(comps[1].getType())) {
				throw new IllegalStateException("unexpected PlayerSnapshotStorage layout");
			}
			MethodHandles.Lookup lookup = MethodHandles.publicLookup();
			MethodHandle formatGetter = lookup.unreflect(comps[0].getAccessor());
			MethodHandle snapshotsGetter = lookup.unreflect(comps[1].getAccessor());

			Class<?> snapshotCls = Class.forName("io.github.misode.invrestore.data.Snapshot");
			MethodHandle snapshotIdGetter = lookup.unreflect(snapshotCls.getMethod("id"));
			Object rawSnapCodec = snapshotCls.getField("CODEC").get(null);
			if (!(rawSnapCodec instanceof Codec<?>)) {
				throw new IllegalStateException("Snapshot.CODEC is not a Codec");
			}
			Codec<Object> snapshotCodec = (Codec<Object>) rawSnapCodec;

			Class<?> apiCls = Class.forName("eu.pb4.playerdata.api.PlayerDataApi");
			Method getPathMethod = apiCls.getMethod("getPathFor", MinecraftServer.class, UUID.class);
			if (!Path.class.isAssignableFrom(getPathMethod.getReturnType())) {
				throw new IllegalStateException("PlayerDataApi.getPathFor return type mismatch");
			}
			MethodHandle pathGetter = lookup.unreflect(getPathMethod);

			Class<?> storageCls = Class.forName("eu.pb4.playerdata.api.storage.NbtCodecDataStorage");
			if (!storageCls.isInstance(storage)) {
				throw new IllegalStateException("PLAYER_DATA_STORAGE is not NbtCodecDataStorage");
			}
			Method codecMethod = storageCls.getMethod("codec");
			if (!Codec.class.isAssignableFrom(codecMethod.getReturnType())) {
				throw new IllegalStateException("NbtCodecDataStorage.codec return type mismatch");
			}
			MethodHandle storageCodecGetter = lookup.unreflect(codecMethod);

			return new RuntimeBinding(storage, dataCls, formatGetter, snapshotsGetter, snapshotIdGetter,
				storageCodecGetter, snapshotCodec, pathGetter);
		}

		@Override
		public boolean matchesStorage(Object storage) {
			return storage == targetStorage;
		}

		@Override
		public boolean isExpectedData(Object settings) {
			return dataClass.isInstance(settings);
		}

		@Override
		public int format(Object settings) {
			try {
				return (int) formatGetter.invoke(settings);
			} catch (Throwable t) {
				throw sneaky(t);
			}
		}

		@Override
		public List<?> snapshots(Object settings) {
			try {
				return (List<?>) snapshotsGetter.invoke(settings);
			} catch (Throwable t) {
				throw sneaky(t);
			}
		}

		@Override
		public Object snapshotKey(Object snapshot) {
			if (snapshot == null) return null;
			try {
				return snapshotIdGetter.invoke(snapshot);
			} catch (Throwable t) {
				throw sneaky(t);
			}
		}

		@Override
		@SuppressWarnings("unchecked")
		public Codec<Object> storageCodec(Object storage) {
			try {
				return (Codec<Object>) storageCodecGetter.invoke(storage);
			} catch (Throwable t) {
				throw sneaky(t);
			}
		}

		@Override
		public Codec<Object> snapshotCodec() {
			return snapshotCodec;
		}

		@Override
		public Path fileFor(MinecraftServer server, UUID uuid) {
			try {
				Path dir = (Path) pathGetter.invoke(server, uuid);
				return dir.resolve("invrestore.dat");
			} catch (Throwable t) {
				throw sneaky(t);
			}
		}

		@Override
		public DynamicOps<Tag> nbtOps(MinecraftServer server) {
			return server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		}

		private static RuntimeException sneaky(Throwable t) {
			if (t instanceof RuntimeException re) return re;
			if (t instanceof Error err) throw err;
			return new RuntimeException(t);
		}
	}
}
