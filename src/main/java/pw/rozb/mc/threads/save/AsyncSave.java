package pw.rozb.mc.threads.save;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.Util;
import pw.rozb.mc.threads.RozbThreads;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Фоновая запись ванильных файлов автосохранения ({@code <uuid>.dat} игроков и {@code level.dat} мира) с тикового
 * потока ({@code autosave.asyncFiles}).
 *
 * <p>Внутри планового автосохранения ({@link #beginAutoSave} и порций {@link #beginSpreadPlayer}) миксины
 * {@code AutosavePlayerDataMixin} и {@code AutosaveLevelStorageMixin} не отменяют исходный метод {@code save}, а
 * перехватывают только {@code Files.createTempFile}, {@code NbtIo.writeCompressed} и {@code Util.safeReplaceFile}.
 * За счёт этого все {@code @Inject} других модов (например {@code essential_commands}) продолжают работать штатно, а
 * тяжёлое сжатие GZIP и {@code fsync} уходят в единый ограниченный FIFO-поток {@code rozb-threads-autosave-io}.
 *
 * <p>Перед ручным {@code /save-all}, загрузкой/бэкапом данных игрока или мира, закрытием хранилища, остановкой
 * сервера и новым автосохранением выполняется барьер {@link #drain()}, дожидающийся завершения всех поставленных
 * записей. При первой ошибке фоновой записи очередь переключается в синхронный режим до перезапуска сервера.
 */
public final class AsyncSave {
	/** Ёмкость очереди с обратным давлением (как в D2Save: защита от бесконечного роста очереди при застрявшем диске). */
	public static final int QUEUE_CAPACITY = 128;

	/** Отметка, что миксин {@code PlayerDataStorage} встал ({@code AutosavePlayerDataMixin}). */
	public interface PlayerDataHook {
	}

	/** Отметка, что миксин {@code LevelStorageSource.LevelStorageAccess} встал ({@code AutosaveLevelStorageMixin}). */
	public interface LevelStorageHook {
	}

	/** Снимок состояния и счётчиков фоновой записи. */
	public record Snapshot(
		boolean configuredOn,
		boolean active,
		boolean failed,
		long playerSaves,
		long levelSaves,
		long drains,
		long ioErrors
	) {
		public static final Snapshot NONE = new Snapshot(false, false, false, 0, 0, 0, 0);
	}

	/** Приёмник файловой операции (в тестах подменяется). */
	@FunctionalInterface
	interface FileWriter {
		void write(Path dir, String prefix, String suffix, CompoundTag tag, Path target, Path backup) throws IOException;
	}

	private static final FileWriter VANILLA_WRITER = AsyncSave::writeVanillaAtomic;

	private static final class Capture {
		final Path dir;
		final String prefix;
		final String suffix;
		final Path sentinel;
		CompoundTag tag;

		Capture(Path dir, String prefix, String suffix, Path sentinel) {
			this.dir = dir;
			this.prefix = prefix;
			this.suffix = suffix;
			this.sentinel = sentinel;
		}
	}

	private static final class Queue {
		private final ExecutorService executor;
		private final Semaphore slots;
		private volatile boolean failed;
		private volatile boolean closed;

		Queue(int capacity) {
			this.slots = new Semaphore(capacity);
			this.executor = Executors.newSingleThreadExecutor(task -> {
				Thread t = new Thread(task, "rozb-threads-autosave-io");
				t.setDaemon(false);
				return t;
			});
		}

		synchronized boolean submit(Runnable task) {
			if (closed || failed) return false;
			slots.acquireUninterruptibly();
			try {
				executor.execute(() -> {
					try {
						task.run();
					} catch (Throwable err) {
						failed = true;
						IO_ERRORS.incrementAndGet();
						AsyncSave.failed = true;
						RozbThreads.LOG.error("Фоновое автосохранение: ошибка записи на диск, до перезапуска запись "
							+ "идёт синхронно", err);
					} finally {
						slots.release();
					}
				});
				return true;
			} catch (RejectedExecutionException err) {
				slots.release();
				return false;
			} catch (RuntimeException err) {
				slots.release();
				throw err;
			}
		}

		synchronized void drain() {
			if (closed) return;
			Future<?> barrier = executor.submit(() -> {});
			awaitBarrier(barrier);
		}

		synchronized void close() {
			if (closed) return;
			try {
				Future<?> barrier = executor.submit(() -> {});
				awaitBarrier(barrier);
			} catch (RejectedExecutionException ignored) {
				// исполнитель уже остановлен
			}
			closed = true;
			executor.shutdown();
		}

		private static void awaitBarrier(Future<?> barrier) {
			boolean interrupted = false;
			try {
				while (true) {
					try {
						barrier.get();
						break;
					} catch (InterruptedException ignored) {
						interrupted = true;
					} catch (ExecutionException err) {
						throw new IllegalStateException(err.getCause());
					}
				}
			} finally {
				if (interrupted) Thread.currentThread().interrupt();
			}
		}
	}

	private static final ThreadLocal<Integer> OFFLOAD_DEPTH = ThreadLocal.withInitial(() -> 0);
	private static final ThreadLocal<Capture> CAPTURE = new ThreadLocal<>();
	private static final Object QUEUE_LOCK = new Object();

	private static volatile boolean configuredOn;
	private static volatile boolean hooksApplied;
	private static volatile boolean failed;
	private static volatile Queue queue;
	private static volatile FileWriter writer = VANILLA_WRITER;

	private static final AtomicLong PLAYER_SAVES = new AtomicLong();
	private static final AtomicLong LEVEL_SAVES = new AtomicLong();
	private static final AtomicLong DRAINS = new AtomicLong();
	private static final AtomicLong IO_ERRORS = new AtomicLong();

	private AsyncSave() {
	}

	/** Настройка флага при старте мода (до {@code SERVER_STARTED}). */
	public static void configure(boolean enabled) {
		configuredOn = enabled;
	}

	/** Итог проверки миксинов при старте сервера; при активном флаге сбрасывает отказ и открывает очередь. */
	public static void onServerStarted(boolean hooksOk) {
		hooksApplied = hooksOk;
		if (configuredOn && hooksOk) {
			failed = false;
			ensureQueue();
		}
	}

	public static boolean configuredOn() {
		return configuredOn;
	}

	/** Активна ли фоновая запись прямо сейчас. */
	public static boolean active() {
		Queue q = queue;
		return configuredOn && hooksApplied && !failed && (q == null || !q.closed);
	}

	public static Snapshot snapshot() {
		return new Snapshot(configuredOn, active(), failed, PLAYER_SAVES.get(), LEVEL_SAVES.get(), DRAINS.get(),
			IO_ERRORS.get());
	}

	/**
	 * Начало {@code MinecraftServer.autoSave}: при плановом сохранении сначала закрывает хвост прошлой очереди и
	 * разрешает фоновую запись файлов на текущем потоке. Возвращает {@code true}, если глубина была увеличена.
	 */
	public static boolean beginAutoSave(boolean planned) {
		if (!planned || !shouldOffloadAcceptingContext()) return false;
		drain();
		enterOffload();
		return true;
	}

	public static void endAutoSave(boolean entered) {
		if (entered) leaveOffload();
	}

	/** Начало сохранения игрока внутри порции {@code AutosavePlayerListMixin}. */
	public static boolean beginSpreadPlayer() {
		if (!shouldOffloadAcceptingContext()) return false;
		enterOffload();
		return true;
	}

	public static void endSpreadPlayer(boolean entered) {
		if (entered) leaveOffload();
	}

	/** Находится ли текущий поток внутри контекста фоновой записи. */
	public static boolean inOffload() {
		return OFFLOAD_DEPTH.get() > 0;
	}

	/** Нужно ли прямо сейчас перехватывать файловую запись в фоновую очередь. */
	public static boolean shouldOffload() {
		return configuredOn && hooksApplied && !failed && !isClosed() && inOffload();
	}

	private static boolean shouldOffloadAcceptingContext() {
		return configuredOn && hooksApplied && !failed && !isClosed();
	}

	private static void enterOffload() {
		OFFLOAD_DEPTH.set(OFFLOAD_DEPTH.get() + 1);
	}

	private static void leaveOffload() {
		int next = OFFLOAD_DEPTH.get() - 1;
		if (next <= 0) OFFLOAD_DEPTH.remove();
		else OFFLOAD_DEPTH.set(next);
	}

	/** Перехват {@code Files.createTempFile} внутри {@code PlayerDataStorage.save} / {@code saveLevelData}. */
	public static Path beginCapture(Path dir, String prefix, String suffix) {
		Objects.requireNonNull(dir, "dir");
		String p = prefix == null ? "tmp" : prefix;
		String s = suffix == null ? ".dat" : suffix;
		Path sentinel = dir.resolve("__rozb_threads_deferred__" + System.nanoTime() + ".tmp");
		CAPTURE.set(new Capture(dir, p, s, sentinel));
		return sentinel;
	}

	/** Перехват {@code NbtIo.writeCompressed(tag, path)}: запоминает тег, если путь — наш sentinel. */
	public static boolean captureTag(Path path, CompoundTag tag) {
		Capture cap = CAPTURE.get();
		if (cap == null || cap.sentinel != path || tag == null) return false;
		cap.tag = tag;
		return true;
	}

	/**
	 * Перехват {@code Util.safeReplaceFile(target, temp, backup)}: отправляет накопленный тег в FIFO-очередь, либо
	 * дописывает синхронно в случае отказа/закрытия очереди.
	 */
	public static boolean finishCapture(Path temp, Path target, Path backup, boolean copyTag, boolean isPlayer) {
		Capture cap = CAPTURE.get();
		if (cap == null || cap.sentinel != temp) return false;
		CAPTURE.remove();
		if (cap.tag == null) return false;
		CompoundTag snapshot = copyTag ? cap.tag.copy() : cap.tag;
		FileWriter w = writer;
		Queue q = !failed && configuredOn && hooksApplied ? ensureQueue() : null;
		if (q != null && q.submit(() -> runWrite(w, cap.dir, cap.prefix, cap.suffix, snapshot, target, backup))) {
			if (isPlayer) PLAYER_SAVES.incrementAndGet();
			else LEVEL_SAVES.incrementAndGet();
			return true;
		}
		// очередь уже в отказе или закрыта — дожидаемся прежних записей и пишем синхронно тем же форматом
		drain();
		runWrite(w, cap.dir, cap.prefix, cap.suffix, snapshot, target, backup);
		return true;
	}

	/** Очищает {@code ThreadLocal} захвата в {@code finally} обёртки метода сохранения. */
	public static void clearCapture() {
		CAPTURE.remove();
	}

	/** Барьер: ждёт завершения всех поставленных на текущий момент фоновых записей. */
	public static void drain() {
		Queue q = queue;
		if (q == null || q.closed) return;
		DRAINS.incrementAndGet();
		q.drain();
	}

	/** Полный сброс очереди и остановка потока при выключении сервера ({@code SERVER_STOPPED}). */
	public static void shutdown() {
		Queue q;
		synchronized (QUEUE_LOCK) {
			q = queue;
			queue = null;
		}
		if (q != null) q.close();
		CAPTURE.remove();
		OFFLOAD_DEPTH.remove();
	}

	private static boolean isClosed() {
		Queue q = queue;
		return q != null && q.closed;
	}

	private static Queue ensureQueue() {
		Queue q = queue;
		if (q != null && !q.closed) return q;
		synchronized (QUEUE_LOCK) {
			q = queue;
			if (q == null || q.closed) {
				q = new Queue(QUEUE_CAPACITY);
				queue = q;
			}
			return q;
		}
	}

	private static void runWrite(FileWriter w, Path dir, String prefix, String suffix, CompoundTag tag,
			Path target, Path backup) {
		try {
			w.write(dir, prefix, suffix, tag, target, backup);
		} catch (IOException err) {
			throw new UncheckedIOException(err);
		}
	}

	private static void writeVanillaAtomic(Path dir, String prefix, String suffix, CompoundTag tag,
			Path target, Path backup) throws IOException {
		Path tmp = Files.createTempFile(dir, prefix, suffix);
		boolean replaced = false;
		try {
			NbtIo.writeCompressed(tag, tmp);
			Util.safeReplaceFile(target, tmp, backup);
			replaced = true;
			if (Files.exists(tmp)) {
				throw new IOException("Не удалось заменить " + target + "; несохранённый снимок остался в " + tmp);
			}
		} finally {
			if (!replaced) {
				try {
					Files.deleteIfExists(tmp);
				} catch (IOException ignored) {
					// если временный файл не удалось удалить, важнее не скрыть исходную ошибку записи
				}
			}
		}
	}

	// ---- тестовые точки ----

	static void resetForTest() {
		resetForTest(VANILLA_WRITER, QUEUE_CAPACITY);
	}

	static void resetForTest(FileWriter testWriter, int capacity) {
		shutdown();
		writer = testWriter == null ? VANILLA_WRITER : testWriter;
		configuredOn = false;
		hooksApplied = false;
		failed = false;
		PLAYER_SAVES.set(0);
		LEVEL_SAVES.set(0);
		DRAINS.set(0);
		IO_ERRORS.set(0);
		synchronized (QUEUE_LOCK) {
			queue = new Queue(capacity);
		}
	}
}
