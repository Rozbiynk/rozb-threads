package pw.rozb.mc.threads.save;

import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.Chunk;
import pw.rozb.mc.threads.save.InvRestoreChunkCodec.RawEntry;
import pw.rozb.mc.threads.save.InvRestoreMemoryCache.CachedState;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Выделенный фоновый I/O-исполнитель {@link InvRestoreCache} со схлопыванием по UUID и барьерами.
 *
 * <p><b>Порядок блокировок:</b>
 * <ul>
 *     <li>{@code PENDING.compute(...)} всегда внешний по отношению к {@code synchronized (slot)}.</li>
 *     <li>{@code ex.execute(...)} всегда вызывается снаружи {@code PENDING.compute(...)}.</li>
 *     <li>{@code slot.writeLock} всегда захватывается снаружи {@code synchronized (slot)}.</li>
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
		final ReentrantLock writeLock = new ReentrantLock();
		WriteTask task;
		WriteTask inFlight;
		boolean scheduled;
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
	private static volatile ExecutorService executor;
	private static volatile boolean stopped;
	static final AtomicLong IO_ERRORS = new AtomicLong();

	private InvRestoreAsyncWriter() {
	}

	static void markStarted() {
		stopped = false;
	}

	static int pendingCount() {
		return PENDING.size();
	}

	static void enqueue(UUID uuid, WriteTask task) {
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
		PendingSlot[] holder = new PendingSlot[1];
		boolean[] submit = new boolean[1];
		PENDING.compute(uuid, (k, existing) -> {
			PendingSlot s = existing != null ? existing : new PendingSlot();
			synchronized (s) {
				s.task = task;
				if (!s.scheduled) {
					s.scheduled = true;
					submit[0] = true;
				}
			}
			holder[0] = s;
			return s;
		});
		if (submit[0]) {
			PendingSlot slot = holder[0];
			try {
				ex.execute(() -> drainSlot(uuid, slot));
			} catch (RejectedExecutionException ignored) {
				boolean[] removed = new boolean[1];
				PENDING.computeIfPresent(uuid, (k, s) -> {
					if (s != slot) return s;
					synchronized (s) {
						s.scheduled = false;
						s.task = null;
						if (s.inFlight == null) {
							removed[0] = true;
							return null;
						}
						return s;
					}
				});
				if (removed[0]) {
					markSlotRemoved(slot);
				}
				awaitUuid(uuid);
				writeSyncLocked(slot, uuid, task);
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
					if (task != null) {
						slot.task = null;
						slot.inFlight = task;
					}
				}
				if (task == null) {
					boolean[] done = new boolean[1];
					boolean[] removed = new boolean[1];
					PENDING.computeIfPresent(uuid, (k, s) -> {
						if (s != slot) {
							done[0] = true;
							return s;
						}
						synchronized (s) {
							if (s.task != null) return s;
							s.scheduled = false;
							s.inFlight = null;
							done[0] = true;
							removed[0] = true;
							return null;
						}
					});
					if (removed[0]) {
						markSlotRemoved(slot);
					}
					if (done[0] || !PENDING.containsKey(uuid)) {
						cleanExit = true;
						if (!removed[0]) {
							markSlotRemoved(slot);
						}
						return;
					}
					continue;
				}
				try {
					writeSyncLocked(slot, uuid, task);
				} finally {
					synchronized (slot) {
						slot.inFlight = null;
					}
				}
			}
		} finally {
			if (!cleanExit) {
				PENDING.computeIfPresent(uuid, (k, s) -> {
					if (s != slot) return s;
					synchronized (s) {
						s.scheduled = false;
						s.task = null;
						s.inFlight = null;
						return null;
					}
				});
				markSlotRemoved(slot);
			}
		}
	}

	private static void writeSyncLocked(PendingSlot slot, UUID uuid, WriteTask task) {
		slot.writeLock.lock();
		try {
			writeSync(uuid, task);
		} finally {
			slot.writeLock.unlock();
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
					ex.awaitTermination(5, TimeUnit.SECONDS);
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		List<Map.Entry<UUID, PendingSlot>> entries = new ArrayList<>(PENDING.entrySet());
		for (Map.Entry<UUID, PendingSlot> e : entries) {
			UUID uuid = e.getKey();
			PendingSlot slot = e.getValue();
			WriteTask task;
			synchronized (slot) {
				task = slot.task;
				slot.task = null;
				slot.scheduled = false;
			}
			if (task != null) {
				boolean locked = false;
				try {
					locked = slot.writeLock.tryLock(5, TimeUnit.SECONDS);
					if (locked) {
						writeSync(uuid, task);
					} else {
						RozbThreads.LOG.warn("Кэш InvRestore: не удалось дождаться записи {} за 5 с при остановке, пропуск", uuid);
					}
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					RozbThreads.LOG.warn("Кэш InvRestore: ожидание записи {} при остановке прервано, пропуск", uuid);
				} finally {
					if (locked) slot.writeLock.unlock();
				}
			}
			boolean[] removed = new boolean[1];
			PENDING.computeIfPresent(uuid, (k, s) -> {
				if (s != slot) return s;
				synchronized (s) {
					if (s.task == null && s.inFlight == null && !s.scheduled) {
						removed[0] = true;
						return null;
					}
					return s;
				}
			});
			if (removed[0]) {
				markSlotRemoved(slot);
			}
		}
	}

	static void reset() {
		flushAndShutdown();
		stopped = false;
		PENDING.clear();
		IO_ERRORS.set(0);
	}
}
