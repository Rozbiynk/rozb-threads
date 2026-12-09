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

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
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
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import java.util.zip.GZIPOutputStream;
import java.util.zip.Inflater;

/**
 * Точечное ускорение сохранения мода {@code invrestore} ({@code NbtCodecDataStorage} из {@code player-data-api}):
 * <ol>
 *     <li>Пропуск неизменённых списков снапшотов при 5-минутном автосейве (в {@code player-data-api} нет dirty-флага).</li>
 *     <li>Инкрементальный кэш сжатых NBT-байтов ({@code raw deflate}) на каждый уже обработанный {@code Snapshot} с жёстким
 *     бюджетом памяти (32 МиБ на весь кэш и 4 МиБ на игрока), LRU-вытеснением и очисткой при выходе игрока.</li>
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
		Codec<Object> storageCodec(Object storage);
		Codec<Object> snapshotCodec();
		Path fileFor(MinecraftServer server, UUID uuid);
		DynamicOps<Tag> nbtOps(MinecraftServer server);
	}

	private static final class CachedState {
		final UUID uuid;
		int savedFormat;
		int savedCount;
		Object savedLast;
		volatile boolean savedOnDisk;
		volatile long savedGeneration;
		// После публикации карта байтов не мутируется — читается без блокировки CACHE_LOCK, меняется только целиком.
		volatile IdentityHashMap<Object, byte[]> encodedBytes;
		// Занято в CACHE_LOCK.
		long cachedBytes;

		CachedState(UUID uuid) {
			this.uuid = uuid;
		}
	}

	private static final class PendingSlot {
		Path file;
		int format;
		List<byte[]> snapshots;
		CachedState state;
		long generation;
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
	private static long totalCachedBytes;

	private static final ConcurrentHashMap<UUID, PendingSlot> PENDING = new ConcurrentHashMap<>();
	private static final Object EXECUTOR_LOCK = new Object();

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
				IdentityHashMap<Object, byte[]> bytesMap = null;
				long bytesSum = 0L;
				if (!snaps.isEmpty() && element instanceof CompoundTag root
						&& root.get("snapshots") instanceof ListTag rawList && rawList.size() == snaps.size()) {
					long playerLimit = maxPlayerBytes;
					IdentityHashMap<Object, byte[]> map = new IdentityHashMap<>(Math.max(4, snaps.size()));
					Deflater deflater = new Deflater(Deflater.BEST_SPEED, true);
					boolean ok = true;
					try {
						for (int i = 0; i < snaps.size(); i++) {
							Tag item = rawList.get(i);
							if (!(item instanceof CompoundTag ct)) {
								ok = false;
								break;
							}
							byte[] comp = compressCompound(ct, deflater);
							if (map.put(snaps.get(i), comp) == null) {
								if (bytesSum + comp.length > playerLimit) {
									ok = false;
									EVICTIONS.incrementAndGet();
									break;
								}
								bytesSum += comp.length;
							}
						}
					} finally {
						deflater.end();
					}
					if (ok && !map.isEmpty()) {
						bytesMap = map;
					} else {
						bytesSum = 0L;
					}
				}
				CachedState state = new CachedState(uuid);
				state.savedFormat = format;
				state.savedCount = snaps.size();
				state.savedLast = snaps.isEmpty() ? null : snaps.get(snaps.size() - 1);
				state.savedOnDisk = true;
				synchronized (CACHE_LOCK) {
					expungeCacheLocked();
					CACHE.put(new WeakIdentityKey(decoded, CACHE_QUEUE), state);
					if (bytesMap != null && bytesSum > 0L) {
						state.encodedBytes = bytesMap;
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
			List<byte[]> payload;
			long gen;
			synchronized (state) {
				int size = snaps.size();
				Object last = size == 0 ? null : snaps.get(size - 1);
				if (state.savedOnDisk && state.savedFormat == format && state.savedCount == size && state.savedLast == last) {
					SKIPPED_CLEAN.incrementAndGet();
					return Boolean.TRUE;
				}
				IdentityHashMap<Object, byte[]> existing = state.encodedBytes;
				payload = new ArrayList<>(size);
				long playerLimit = maxPlayerBytes;
				boolean withinPlayerBudget = size > 0;
				IdentityHashMap<Object, byte[]> nextMap = withinPlayerBudget
					? new IdentityHashMap<>(Math.max(4, size))
					: null;
				long nextBytes = 0L;
				DynamicOps<Tag> ops = null;
				Codec<Object> snapCodec = null;
				Deflater deflater = null;
				long newlyEncoded = 0;
				long reused = 0;
				try {
					for (int i = 0; i < size; i++) {
						Object snap = snaps.get(i);
						byte[] comp = existing != null ? existing.get(snap) : null;
						if (comp != null) {
							reused++;
						} else {
							if (ops == null) {
								ops = b.nbtOps(server);
								snapCodec = b.snapshotCodec();
							}
							Optional<Tag> encoded = snapCodec.encodeStart(ops, snap).result();
							if (encoded.isEmpty() || !(encoded.get() instanceof CompoundTag ct)) {
								state.savedOnDisk = false;
								return null;
							}
							if (deflater == null) {
								deflater = new Deflater(Deflater.BEST_SPEED, true);
							}
							comp = compressCompound(ct, deflater);
							newlyEncoded++;
						}
						payload.add(comp);
						if (withinPlayerBudget) {
							if (nextMap.put(snap, comp) == null) {
								if (nextBytes + comp.length <= playerLimit) {
									nextBytes += comp.length;
								} else {
									withinPlayerBudget = false;
									nextMap = null;
									nextBytes = 0L;
									EVICTIONS.incrementAndGet();
								}
							}
						}
					}
				} finally {
					if (deflater != null) deflater.end();
				}
				if (newlyEncoded > 0) ENCODED_NEW.addAndGet(newlyEncoded);
				if (reused > 0) REUSED_TAGS.addAndGet(reused);
				synchronized (CACHE_LOCK) {
					expungeCacheLocked();
					totalCachedBytes = Math.max(0L, totalCachedBytes - state.cachedBytes);
					if (withinPlayerBudget && nextMap != null && !nextMap.isEmpty() && nextBytes > 0L) {
						state.encodedBytes = nextMap;
						state.cachedBytes = nextBytes;
						totalCachedBytes += nextBytes;
						CachedState prev = BY_UUID_LRU.put(uuid, state);
						if (prev != null && prev != state) {
							clearStateBytesLocked(prev, false);
						}
						enforceTotalBudgetLocked(uuid);
					} else {
						state.encodedBytes = null;
						state.cachedBytes = 0L;
						if (BY_UUID_LRU.get(uuid) == state) {
							BY_UUID_LRU.remove(uuid);
						}
					}
				}
				gen = ++state.savedGeneration;
				state.savedFormat = format;
				state.savedCount = size;
				state.savedLast = last;
				state.savedOnDisk = true;
			}
			Path file = b.fileFor(server, uuid);
			enqueue(uuid, file, format, payload, state, gen);
			SAVED_ASYNC.incrementAndGet();
			return Boolean.TRUE;
		} catch (Exception t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось подготовить запись для {}, передаём оригиналу ({})",
				uuid, t.toString());
			return null;
		}
	}

	private static byte[] compressCompound(CompoundTag tag, Deflater deflater) throws IOException {
		deflater.reset();
		ByteArrayOutputStream baos = new ByteArrayOutputStream(512);
		try (DataOutputStream dos = new DataOutputStream(new DeflaterOutputStream(baos, deflater, 1024, false))) {
			tag.write(dos);
		}
		return baos.toByteArray();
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
		if (state.cachedBytes > 0L || state.encodedBytes != null) {
			totalCachedBytes = Math.max(0L, totalCachedBytes - state.cachedBytes);
			state.cachedBytes = 0L;
			state.encodedBytes = null;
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

	private static void enqueue(UUID uuid, Path file, int format, List<byte[]> snapshots, CachedState state, long gen) {
		if (stopped) {
			awaitUuid(uuid);
			writeSync(uuid, file, format, snapshots, state, gen);
			return;
		}
		ExecutorService ex = executor();
		if (ex == null || stopped) {
			awaitUuid(uuid);
			writeSync(uuid, file, format, snapshots, state, gen);
			return;
		}
		PendingSlot slot = PENDING.computeIfAbsent(uuid, ignored -> new PendingSlot());
		boolean needSubmit;
		synchronized (slot) {
			slot.file = file;
			slot.format = format;
			slot.snapshots = snapshots;
			slot.state = state;
			slot.generation = gen;
			needSubmit = !slot.scheduled;
			if (needSubmit) slot.scheduled = true;
		}
		if (needSubmit) {
			try {
				ex.execute(() -> drainSlot(uuid, slot));
			} catch (RejectedExecutionException ignored) {
				synchronized (slot) {
					slot.scheduled = false;
					slot.snapshots = null;
					slot.file = null;
					slot.state = null;
					slot.notifyAll();
				}
				awaitUuid(uuid);
				writeSync(uuid, file, format, snapshots, state, gen);
			}
		}
	}

	private static void drainSlot(UUID uuid, PendingSlot slot) {
		boolean cleanExit = false;
		try {
			while (true) {
				Path file;
				int format;
				List<byte[]> snapshots;
				CachedState state;
				long gen;
				synchronized (slot) {
					snapshots = slot.snapshots;
					if (snapshots == null) {
						slot.scheduled = false;
						slot.file = null;
						slot.state = null;
						slot.notifyAll();
						cleanExit = true;
						return;
					}
					file = slot.file;
					format = slot.format;
					state = slot.state;
					gen = slot.generation;
					slot.snapshots = null;
					slot.file = null;
					slot.state = null;
				}
				writeSync(uuid, file, format, snapshots, state, gen);
			}
		} finally {
			if (!cleanExit) {
				synchronized (slot) {
					slot.scheduled = false;
					slot.snapshots = null;
					slot.file = null;
					slot.state = null;
					slot.notifyAll();
				}
			}
		}
	}

	private static void writeSync(UUID uuid, Path file, int format, List<byte[]> snapshots, CachedState state, long gen) {
		try {
			writeAtomically(file, format, snapshots);
		} catch (Exception t) {
			IO_ERRORS.incrementAndGet();
			RozbThreads.LOG.error("Кэш InvRestore: ошибка записи {} для {}: {}", file, uuid, t.toString());
			if (state != null && state.savedGeneration == gen) {
				state.savedOnDisk = false;
			}
		} catch (Error err) {
			IO_ERRORS.incrementAndGet();
			if (state != null && state.savedGeneration == gen) {
				state.savedOnDisk = false;
			}
			RozbThreads.LOG.error("Кэш InvRestore: критическая ошибка записи {} для {}", file, uuid, err);
			throw err;
		}
	}

	/** Потоковая запись root-CompoundTag в GZIP-файл напрямую из сжатых снапшотов без аллокации NBT-дерева в куче. */
	private static void writeAtomically(Path file, int format, List<byte[]> compressedSnapshots) throws IOException {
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
				dos.writeByte(compressedSnapshots.isEmpty() ? Tag.TAG_END : Tag.TAG_COMPOUND);
				dos.writeInt(compressedSnapshots.size());
				for (int i = 0, size = compressedSnapshots.size(); i < size; i++) {
					byte[] comp = compressedSnapshots.get(i);
					inflater.reset();
					inflater.setInput(comp);
					while (!inflater.finished()) {
						int n;
						try {
							n = inflater.inflate(buf);
						} catch (DataFormatException e) {
							throw new IOException("corrupted compressed snapshot NBT", e);
						}
						if (n > 0) {
							dos.write(buf, 0, n);
						} else if (inflater.needsInput() || inflater.needsDictionary()) {
							throw new IOException("truncated compressed snapshot NBT");
						}
					}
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
			while (slot.scheduled || slot.snapshots != null) {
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
			Path file;
			int format;
			List<byte[]> snapshots;
			CachedState state;
			long gen;
			synchronized (slot) {
				snapshots = slot.snapshots;
				file = slot.file;
				format = slot.format;
				state = slot.state;
				gen = slot.generation;
				slot.snapshots = null;
				slot.file = null;
				slot.state = null;
				slot.scheduled = false;
				slot.notifyAll();
			}
			if (snapshots != null && file != null) {
				writeSync(e.getKey(), file, format, snapshots, state, gen);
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
		synchronized (CACHE_LOCK) {
			CACHE.clear();
			BY_UUID_LRU.clear();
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
		private final MethodHandle storageCodecGetter;
		private final Codec<Object> snapshotCodec;
		private final MethodHandle pathGetter;

		private RuntimeBinding(Object targetStorage, Class<?> dataClass, MethodHandle formatGetter,
				MethodHandle snapshotsGetter, MethodHandle storageCodecGetter, Codec<Object> snapshotCodec,
				MethodHandle pathGetter) {
			this.targetStorage = targetStorage;
			this.dataClass = dataClass;
			this.formatGetter = formatGetter;
			this.snapshotsGetter = snapshotsGetter;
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

			return new RuntimeBinding(storage, dataCls, formatGetter, snapshotsGetter, storageCodecGetter,
				snapshotCodec, pathGetter);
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
