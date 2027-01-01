package pw.rozb.mc.threads.save;

import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.Chunk;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.RawEntry;
import pw.rozb.mc.threads.save.InvRestoreMemoryCache.CachedState;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Выделенный фоновый I/O-исполнитель {@link InvRestoreCache} со схлопыванием по UUID и барьерами.
 *
 * <p><b>Порядок блокировок:</b>
 * <ul>
 *     <li>{@code PENDING.compute(...)} всегда внешний по отношению к {@code synchronized (slot)}.</li>
 *     <li>{@code ex.execute(...)} всегда вызывается снаружи {@code PENDING.compute(...)}.</li>
 *     <li>{@code EXECUTOR_LOCK} защищает приём и остановку. Ожидание и I/O — за его пределами.</li>
 *     <li>Внутри {@code writeSync}: строго {@code synchronized (state) -> synchronized (CACHE_LOCK)}.</li>
 * </ul>
 */
final class InvRestoreAsyncWriter {
	/** Задача фоновой записи: всё, что нужно {@code writeAtomically}, и метаданные для коммита состояния после успеха. */
	record WriteTask(Path file, int format, int snapshotCount, boolean usesDiskPrefix, int diskPrefixCount,
			List<Chunk> ramChunks, List<RawEntry> rawTail, Object[] allKeys, boolean cacheAllowed, long cacheEpoch,
			CachedState state, long generation) {
	}

	private static final class PendingSlot {
		WriteTask task;
		boolean removed;
	}

	private static void markSlotRemoved(PendingSlot slot) {
		synchronized (slot) {
			slot.removed = true;
			slot.notifyAll();
		}
	}

	private static final ConcurrentHashMap<UUID, PendingSlot> PENDING = new ConcurrentHashMap<>();
	private static final Object EXECUTOR_LOCK = new Object();
	private static ExecutorService executor;
	private static volatile boolean stopped;
	static final AtomicLong IO_ERRORS = new AtomicLong();

	private InvRestoreAsyncWriter() {
	}

	static void markStarted() {
		synchronized (EXECUTOR_LOCK) {
			if (executor != null && executor.isShutdown() && !executor.isTerminated()) {
				throw new IllegalStateException("InvRestore writer still shutting down");
			}
			if (executor != null && executor.isTerminated()) executor = null;
			stopped = false;
		}
	}

	static int pendingCount() {
		return PENDING.size();
	}

	static void enqueue(UUID uuid, WriteTask task) {
		synchronized (EXECUTOR_LOCK) {
			if (!stopped) {
				ExecutorService ex = executor();
				PendingSlot[] created = new PendingSlot[1];
				PENDING.compute(uuid, (k, slot) -> {
					if (slot == null) slot = created[0] = new PendingSlot();
					synchronized (slot) {
						slot.task = task;
					}
					return slot;
				});
				if (created[0] != null) ex.execute(() -> drainSlot(uuid, created[0]));
				return;
			}
		}
		awaitUuid(uuid);
		writeSync(uuid, task);
	}

	private static void drainSlot(UUID uuid, PendingSlot slot) {
		try {
			while (true) {
				WriteTask task;
				synchronized (slot) {
					task = slot.task;
					slot.task = null;
				}
				if (task != null) {
					writeSync(uuid, task);
					continue;
				}
				// Между чтением и удалением могла прийти ещё одна запись.
				if (PENDING.computeIfPresent(uuid, (k, current) -> {
					if (current != slot) return current;
					synchronized (slot) {
						return slot.task == null ? null : slot;
					}
				}) != slot) return;
			}
		} finally {
			PENDING.remove(uuid, slot);
			markSlotRemoved(slot);
		}
	}

	private static void writeSync(UUID uuid, WriteTask task) {
		List<Chunk> builtAllChunks = null;
		try {
			InvRestoreChunkCodec.writeAtomically(task);
			if (task.cacheAllowed() && !task.usesDiskPrefix() && !stopped) {
				builtAllChunks = InvRestoreChunkCodec.buildCacheChunks(task.ramChunks(), task.rawTail());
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
					InvRestoreMemoryCache.storeCompressedChunks(uuid, task.state(), task.cacheEpoch(), builtAllChunks, stopped);
				}
			}
		} catch (Exception t) {
			IO_ERRORS.incrementAndGet();
			RozbThreads.LOG.error("Кэш InvRestore: ошибка записи {} для {}: {}", task.file(), uuid, t.toString());
			resetStateOnFailure(task);
		} catch (Error err) {
			IO_ERRORS.incrementAndGet();
			resetStateOnFailure(task);
			RozbThreads.LOG.error("Кэш InvRestore: критическая ошибка записи {} для {}", task.file(), uuid, err);
			throw err;
		}
	}

	private static void resetStateOnFailure(WriteTask task) {
		synchronized (task.state()) {
			task.state().diskPrefixValid = false;
			task.state().diskResetGen = Math.max(task.state().diskResetGen, task.generation() + 1);
			task.state().pendingTail = List.of();
			task.state().pendingRamChunks = List.of();
			if (task.state().savedGeneration == task.generation()) {
				task.state().savedOnDisk = false;
			}
		}
	}

	/** Только под EXECUTOR_LOCK. */
	private static ExecutorService executor() {
		if (executor == null) {
			executor = Executors.newSingleThreadExecutor(r -> {
				Thread t = new Thread(r, "rozb-threads-invrestore-io");
				t.setDaemon(true);
				return t;
			});
		}
		return executor;
	}

	static void awaitUuid(UUID uuid) {
		boolean interrupted = false;
		try {
			while (true) {
				PendingSlot slot = PENDING.get(uuid);
				if (slot == null) break;
				synchronized (slot) {
					while (!slot.removed) {
						try {
							slot.wait();
						} catch (InterruptedException e) {
							interrupted = true;
						}
					}
				}
			}
		} finally {
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	static void drainAll() {
		if (PENDING.isEmpty()) return;
		for (UUID uuid : new ArrayList<>(PENDING.keySet())) {
			awaitUuid(uuid);
		}
	}

	static void flushAndShutdown() {
		ExecutorService ex;
		synchronized (EXECUTOR_LOCK) {
			stopped = true;
			ex = executor;
			if (ex == null) return;
			ex.shutdown();
		}
		// Только исполнитель владеет принятыми записями. Прерывание ожидания не отменяет запись.
		boolean interrupted = false;
		try {
			long interval = TimeUnit.SECONDS.toNanos(30);
			long deadline = System.nanoTime() + interval;
			while (!ex.isTerminated()) {
				long remaining = deadline - System.nanoTime();
				if (remaining <= 0) {
					RozbThreads.LOG.warn("Кэш InvRestore: продолжаем ждать завершения записи, осталось игроков: {}", pendingCount());
					deadline = System.nanoTime() + interval;
					continue;
				}
				try {
					ex.awaitTermination(remaining, TimeUnit.NANOSECONDS);
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
		} finally {
			synchronized (EXECUTOR_LOCK) {
				if (executor == ex && ex.isTerminated()) executor = null;
			}
			if (interrupted) Thread.currentThread().interrupt();
		}
	}

	static void reset() {
		flushAndShutdown();
		stopped = false;
		PENDING.clear();
		IO_ERRORS.set(0);
	}
}
