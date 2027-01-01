package pw.rozb.mc.threads.area;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Единственная фаза областей мода: на общем замке {@link HandlersLock#GLOBAL}, создаётся при первом обращении.
 * Миры тикают по очереди, поэтому фаза одна.
 */
public final class AreaRuntime {
	/** Запрос точки безопасности: чанк, который должен загрузить главный поток. */
	public record ChunkRequest(ServerChunkCache cache, int x, int z, ChunkStatus status) {
	}

	private static volatile AreaPhase phase;
	private static volatile int areaSize = 8;
	private static volatile int poolThreads = 4;
	private static volatile boolean chunkCache;

	private AreaRuntime() {
	}

	public static void configure(int size, int threads) {
		areaSize = size;
		// встряска: пул больше, чем на хостинге и чем ядер у стенда (свойство JVM, AreaShake)
		poolThreads = AreaShake.pool(System.getProperty(AreaShake.POOL_PROP), threads);
		poolForced = poolThreads != threads;
	}

	private static volatile boolean poolForced;

	/** Пул фазы областей. */
	public static int poolThreads() {
		return poolThreads;
	}

	/** Строка о встряске и пуле из свойства ({@link AreaShake}) или {@code null} — ни того, ни другого. */
	public static String shakeLine() {
		return AreaShake.describe(AreaShake.GLOBAL, poolThreads, poolForced);
	}

	/**
	 * Кэш чанков потоков 64×64 вместо памятки на 4 записи (ключ конфига {@code areaChunkCache}, опытный). Задаёт мод при
	 * запуске, до первой фазы.
	 */
	public static void chunkCache(boolean on) {
		chunkCache = on;
	}

	/** Размер области в чанках. */
	public static int areaSize() {
		return areaSize;
	}

	public static AreaPhase phase() {
		AreaPhase p = phase;
		if (p == null) {
			synchronized (AreaRuntime.class) {
				p = phase;
				if (p == null) {
					p = new AreaPhase(poolThreads, "rozb-threads-area-", HandlersLock.GLOBAL);
					p.chunkCache(chunkCache);
					phase = p;
				}
			}
		}
		return p;
	}

	/** Фаза, если она уже создана (для потоков области — без создания). */
	public static AreaPhase existing() {
		return phase;
	}

	/**
	 * Работа главному потоку из потока области, пока все области стоят (точка безопасности): то, что меняет общие на мир
	 * структуры, которые в фазе должны только читаться. Возвращается, когда главный поток её исполнил.
	 */
	public static void safepoint(Runnable onMain) {
		AreaPhase p = phase;
		if (p == null) throw new IllegalStateException("rozb-threads: точка безопасности без фазы областей");
		p.safepoint(onMain);
	}

	/**
	 * То же с результатом: работа, которой нужен весь мир и ответ сразу (поиск структуры для карты исследователя).
	 * Исключение из работы возвращается вызвавшему потоку области — как если бы он исполнил её сам.
	 */
	public static <T> T onMain(java.util.function.Supplier<T> work) {
		AreaPhase p = phase;
		if (p == null) throw new IllegalStateException("rozb-threads: точка безопасности без фазы областей");
		return onMain(p, work);
	}

	@SuppressWarnings("unchecked")
	static <T> T onMain(AreaPhase p, java.util.function.Supplier<T> work) {
		// ячейки пишет главный поток под монитором фазы, поток области читает их, проснувшись на том же мониторе
		Object[] out = new Object[2];
		p.safepoint((Runnable) () -> {
			try {
				out[0] = work.get();
			} catch (Throwable t) {
				out[1] = t;
			}
		});
		if (out[1] != null) throw AreaRuntime.<RuntimeException>sneak((Throwable) out[1]);
		return (T) out[0];
	}

	@SuppressWarnings("unchecked")
	private static <E extends Throwable> E sneak(Throwable t) throws E {
		throw (E) t;
	}

	/** Поток области попросил чанк, которого нет: точка безопасности. Зовётся из миксина в потоке области. */
	public static ChunkAccess loadChunk(ServerChunkCache cache, int x, int z, ChunkStatus status) {
		AreaPhase p = phase;
		if (p == null) return null;
		return (ChunkAccess) p.safepoint(new ChunkRequest(cache, x, z, status));
	}

	/** Исполнение запросов точки безопасности: главный поток, все потоки областей стоят. */
	public static void pump(java.util.List<AreaPhase.Request> reqs) {
		for (AreaPhase.Request q : reqs) {
			if (q.what instanceof ChunkRequest c) q.result = c.cache().getChunk(c.x(), c.z(), c.status(), true);
			else if (q.what instanceof Runnable r) r.run();
		}
		// загрузка чанка прокачивает задачи главного потока, среди них команды: счётчик Carpet могли включить только что
		AreaPhase p = phase;
		if (p != null) p.serial(AreaSerial.now());
		// по той же причине: игроки могли сдвинуться, правило — смениться; снимки спавна собрать заново
		AreaSpawn.refresh();
	}

	/**
	 * Строка отчёта о кэше чанков потоков с прошлого вызова: попадания, промахи (дочитано из holder) и их доля; без
	 * ключа {@code areaChunkCache} или без фазы — {@code null}. Главный поток.
	 */
	public static String chunkCacheLine() {
		AreaPhase p = phase;
		if (!chunkCache || p == null) return null;
		return chunkCacheLine(p.takeChunkCacheStats());
	}

	static String chunkCacheLine(AreaPhase.CacheStats s) {
		long all = s.hits() + s.misses();
		return "Кэш чанков потоков областей (areaChunkCache): попаданий " + s.hits() + ", промахов " + s.misses()
			+ ", доля попаданий " + (all == 0 ? "—" : String.format(java.util.Locale.ROOT, "%.1f %%", 100.0 * s.hits() / all));
	}

	/** Освободить все ссылки на выгруженный мир. Главный поток. */
	public static void forgetLevel(net.minecraft.server.level.ServerLevel level) {
		AreaSpawn.forget(level);
		AreaChunks.forget(level);
		AreaPhase p = phase;
		if (p != null) p.forgetLevel(level);
	}

	public static void close() {
		synchronized (AreaRuntime.class) {
			AreaPhase p = phase;
			phase = null;
			if (p != null) p.close();
		}
		AreaEntities.reset();
		AreaChunks.reset();
		AreaSpawn.reset();
		AreaGate.resetLines();
	}
}
