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
import java.util.HashMap;
import java.util.IdentityHashMap;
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

/**
 * Точечное ускорение сохранения мода {@code invrestore} ({@code NbtCodecDataStorage} из {@code player-data-api}):
 * <ol>
 *     <li>Пропуск неизменённых списков снапшотов при 5-минутном автосейве (в {@code player-data-api} нет dirty-флага).</li>
 *     <li>Инкрементальный кэш закодированных NBT-тегов на каждый уже обработанный {@code Snapshot}: при добавлении
 *     нового снапшота через {@code Codec} проходит только он, а не вся накопленная история игрока.</li>
 *     <li>Фоновая атомарная GZIP-запись на одном выделенном I/O-потоке со схлопыванием по UUID, барьером перед
 *     {@code load}/удалением и полным сбросом при остановке сервера.</li>
 * </ol>
 *
 * <p>Формат файла {@code invrestore.dat} на диске остаётся тем же самым. Compile-time зависимости от
 * {@code invrestore} и {@code player-data-api} нет: привязка строится через reflection один раз при запуске сервера.
 */
public final class InvRestoreCache {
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

	/** Неизменяемый снимок счётчиков кэша с запуска. */
	public record Snapshot(Mark mark, long loads, long skippedClean, long savedAsync, long encodedNew, long reusedTags,
			long ioErrors) {
		public static final Snapshot NONE = new Snapshot(Mark.OFF, 0, 0, 0, 0, 0, 0);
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
		int savedFormat;
		int savedCount;
		Object savedLast;
		volatile boolean savedOnDisk;
		volatile long savedGeneration;
		IdentityHashMap<Object, Tag> encodedTags = new IdentityHashMap<>();
	}

	private static final class PendingSlot {
		Path file;
		CompoundTag tag;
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
	private static final ConcurrentHashMap<UUID, PendingSlot> PENDING = new ConcurrentHashMap<>();
	private static final Object EXECUTOR_LOCK = new Object();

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
		} catch (Throwable t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось привязаться к invrestore/player-data-api ({}); "
				+ "сохранение идёт прежним путём", t.toString());
			binding = null;
			mark = Mark.NOT_APPLIED;
			return false;
		}
	}

	public static Snapshot snapshot() {
		return new Snapshot(mark, LOADS.get(), SKIPPED_CLEAN.get(), SAVED_ASYNC.get(), ENCODED_NEW.get(),
			REUSED_TAGS.get(), IO_ERRORS.get());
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
				CachedState state = new CachedState();
				state.savedFormat = format;
				state.savedCount = snaps.size();
				state.savedLast = snaps.isEmpty() ? null : snaps.get(snaps.size() - 1);
				state.savedOnDisk = true;
				if (element instanceof CompoundTag root && root.get("snapshots") instanceof ListTag rawList
						&& rawList.size() == snaps.size()) {
					IdentityHashMap<Object, Tag> map = new IdentityHashMap<>(Math.max(4, snaps.size()));
					for (int i = 0; i < snaps.size(); i++) {
						map.put(snaps.get(i), rawList.get(i));
					}
					state.encodedTags = map;
				}
				synchronized (CACHE_LOCK) {
					expungeCache();
					CACHE.put(new WeakIdentityKey(decoded, CACHE_QUEUE), state);
				}
				LOADS.incrementAndGet();
			}
			return new LoadResult(decoded);
		} catch (Throwable t) {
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
			return null;
		}
		if (!b.isExpectedData(settings)) return null;
		try {
			int format = b.format(settings);
			List<?> snaps = b.snapshots(settings);
			CachedState state = stateFor(settings);
			CompoundTag out;
			long gen;
			synchronized (state) {
				int size = snaps.size();
				Object last = size == 0 ? null : snaps.get(size - 1);
				if (state.savedOnDisk && state.savedFormat == format && state.savedCount == size && state.savedLast == last) {
					SKIPPED_CLEAN.incrementAndGet();
					return Boolean.TRUE;
				}
				boolean shrink = state.encodedTags.size() > size;
				IdentityHashMap<Object, Tag> targetTags = shrink
					? new IdentityHashMap<>(Math.max(4, size))
					: state.encodedTags;
				DynamicOps<Tag> ops = null;
				Codec<Object> snapCodec = null;
				ListTag list = new ListTag();
				long newlyEncoded = 0;
				long reused = 0;
				for (int i = 0; i < size; i++) {
					Object snap = snaps.get(i);
					Tag tag = state.encodedTags.get(snap);
					if (tag != null) {
						if (shrink) targetTags.put(snap, tag);
						list.add(tag);
						reused++;
					} else {
						if (ops == null) {
							ops = b.nbtOps(server);
							snapCodec = b.snapshotCodec();
						}
						Optional<Tag> encoded = snapCodec.encodeStart(ops, snap).result();
						if (encoded.isEmpty()) {
							state.savedOnDisk = false;
							return null;
						}
						Tag fresh = encoded.get();
						targetTags.put(snap, fresh);
						list.add(fresh);
						newlyEncoded++;
					}
				}
				if (shrink) state.encodedTags = targetTags;
				if (newlyEncoded > 0) ENCODED_NEW.addAndGet(newlyEncoded);
				if (reused > 0) REUSED_TAGS.addAndGet(reused);
				out = new CompoundTag();
				out.putInt("format_version", format);
				out.put("snapshots", list);
				gen = ++state.savedGeneration;
				state.savedFormat = format;
				state.savedCount = size;
				state.savedLast = last;
				state.savedOnDisk = true;
			}
			Path file = b.fileFor(server, uuid);
			enqueue(uuid, file, out, state, gen);
			SAVED_ASYNC.incrementAndGet();
			return Boolean.TRUE;
		} catch (Throwable t) {
			RozbThreads.LOG.warn("Кэш InvRestore: не удалось подготовить запись для {}, передаём оригиналу ({})",
				uuid, t.toString());
			return null;
		}
	}

	private static CachedState stateFor(Object settings) {
		synchronized (CACHE_LOCK) {
			expungeCache();
			return CACHE.computeIfAbsent(new WeakIdentityKey(settings, CACHE_QUEUE), ignored -> new CachedState());
		}
	}

	private static void expungeCache() {
		Reference<?> ref;
		while ((ref = CACHE_QUEUE.poll()) != null) {
			CACHE.remove(ref);
		}
	}

	private static void enqueue(UUID uuid, Path file, CompoundTag tag, CachedState state, long gen) {
		if (stopped) {
			awaitUuid(uuid);
			writeSync(uuid, file, tag, state, gen);
			return;
		}
		ExecutorService ex = executor();
		if (ex == null || stopped) {
			awaitUuid(uuid);
			writeSync(uuid, file, tag, state, gen);
			return;
		}
		PendingSlot slot = PENDING.computeIfAbsent(uuid, ignored -> new PendingSlot());
		boolean needSubmit;
		synchronized (slot) {
			slot.file = file;
			slot.tag = tag;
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
					slot.tag = null;
					slot.file = null;
					slot.state = null;
					slot.notifyAll();
				}
				awaitUuid(uuid);
				writeSync(uuid, file, tag, state, gen);
			}
		}
	}

	private static void drainSlot(UUID uuid, PendingSlot slot) {
		while (true) {
			Path file;
			CompoundTag tag;
			CachedState state;
			long gen;
			synchronized (slot) {
				tag = slot.tag;
				if (tag == null) {
					slot.scheduled = false;
					slot.file = null;
					slot.state = null;
					slot.notifyAll();
					return;
				}
				file = slot.file;
				state = slot.state;
				gen = slot.generation;
				slot.tag = null;
				slot.file = null;
				slot.state = null;
			}
			writeSync(uuid, file, tag, state, gen);
		}
	}

	private static void writeSync(UUID uuid, Path file, CompoundTag tag, CachedState state, long gen) {
		try {
			writeAtomically(file, tag);
		} catch (Throwable t) {
			IO_ERRORS.incrementAndGet();
			RozbThreads.LOG.error("Кэш InvRestore: ошибка записи {} для {}: {}", file, uuid, t.toString());
			if (state != null && state.savedGeneration == gen) {
				state.savedOnDisk = false;
			}
		}
	}

	private static void writeAtomically(Path file, CompoundTag tag) throws IOException {
		Path parent = file.getParent();
		if (parent != null) Files.createDirectories(parent);
		Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
		try {
			NbtIo.writeCompressed(tag, tmp);
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException ignored) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		} finally {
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
			while (slot.scheduled || slot.tag != null) {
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
			CompoundTag tag;
			CachedState state;
			long gen;
			synchronized (slot) {
				tag = slot.tag;
				file = slot.file;
				state = slot.state;
				gen = slot.generation;
				slot.tag = null;
				slot.file = null;
				slot.state = null;
				slot.scheduled = false;
				slot.notifyAll();
			}
			if (tag != null && file != null) {
				writeSync(e.getKey(), file, tag, state, gen);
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

	/** Для тестов: полный сброс состояния и остановка фонового потока. */
	static void resetForTest() {
		flushAndShutdown();
		stopped = false;
		configuredOn = false;
		mark = Mark.OFF;
		binding = null;
		synchronized (CACHE_LOCK) {
			CACHE.clear();
		}
		PENDING.clear();
		LOADS.set(0);
		SKIPPED_CLEAN.set(0);
		SAVED_ASYNC.set(0);
		ENCODED_NEW.set(0);
		REUSED_TAGS.set(0);
		IO_ERRORS.set(0);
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
		static RuntimeBinding resolve() throws Throwable {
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
