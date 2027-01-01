package pw.rozb.mc.threads.area;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Фаза областей (этап 2, и «Главный поток в фазе областей»): свой пул потоков-демонов
 * {@code rozb-threads-area-N}, раздача областей с замком 3×3, точка безопасности, общий замок обработчиков, сторож.
 * Чистая Java, без классов Minecraft — проверяется юнит-тестами.
 *
 * <p><b>Раздача.</b> Главный поток отдаёт список областей и ждёт барьера. Рабочий берёт первую область списка, замок
 * 3×3 которой не пересекается с областями в работе; нет такой — ждёт. Отдельных замков на область нет: владение ведёт
 * один монитор фазы, поэтому взаимной блокировки на замках областей быть не может.
 *
 * <p><b>Точка безопасности.</b> Работе области нужно то, что умеет только главный поток (загрузить чанк):
 * {@link #safepoint} ставит запрос и останавливает поток. Раздача областей приостанавливается; когда ни один рабочий не
 * исполняет работу (каждый закончил область, стоит в точке безопасности или ждёт общий замок), главный поток зовёт
 * {@link Pump} со всеми накопившимися запросами — в этот момент он единственный, кто трогает мир. Затем потоки
 * продолжают.
 *
 * <p><b>Общий замок обработчиков</b> ({@link HandlersLock}, {@link #lockHandlers}) — реентерабельный замок, на мониторе
 * которого и построена фаза: поток,
 * ждущий его, считается остановленным, а пока идёт точка безопасности, новый владелец появиться не может. Поток вправе
 * уйти в точку безопасности, держа замок. Главному потоку внутри {@link Pump} замок не нужен и не выдаётся (его может
 * держать остановленный рабочий): {@link #lockHandlers} там проходит сразу — все потоки областей стоят. Монитор фазы на
 * время {@link Pump} остаётся у главного потока, поэтому ни новый владелец замка, ни новая область появиться не могут.
 *
 * <p><b>Сторож.</b> {@link #run} ждёт барьера не дольше срока; время самих точек безопасности в срок не входит (там
 * работает главный поток, и зависнуть на нём — дело ванильного сторожа). Истёк — стеки потоков пула пишутся в отчёт, фаза
 * помечается сломанной ({@link #broken}) и больше не запускается: зависший поток мог остаться в работе. Исключение в
 * работе области или в {@link Pump}: раздача прекращается, начатые области доделываются, исключение возвращается
 * главному; фаза тоже считается сломанной (часть областей в этом тике не отработала).
 *
 * <p><b>В один поток.</b> {@link #serial} — раздача по одной области: новая не начинается, пока в работе есть хоть одна.
 * Работа по-прежнему идёт в потоке пула (проверки потока, очереди барьера и точка безопасности те же), но мир в каждый
 * момент трогает один поток. Для чужих счётчиков без защиты (команды Carpet, {@link AreaSerial}) и отладки.
 */
public final class AreaPhase implements AutoCloseable {
	/** Работа одной области; зовётся в потоке пула под замком 3×3 этой области. */
	@FunctionalInterface
	public interface Work {
		void run(long area) throws Exception;
	}

	/** Обслуживание точки безопасности на главном потоке: исполнить запросы и записать {@link Request#result}. */
	@FunctionalInterface
	public interface Pump {
		void run(List<Request> requests) throws Exception;
	}

	/** Запрос к главному потоку: что нужно (смысл полей задаёт вызывающий) и ответ. */
	public static final class Request {
		public final long area;
		public final Object what;
		public volatile Object result;
		boolean done;

		Request(long area, Object what) {
			this.area = area;
			this.what = what;
		}
	}

	public enum Outcome {
		DONE, FAILED, TIMEOUT
	}

	/**
	 * Итог фазы. {@code safepoints} — сколько раз главный поток обслуживал точку безопасности, {@code requests} —
	 * сколько запросов, {@code pumpNanos} — время в {@link Pump}, {@code stallNanos} — сколько потоки простояли в ожидании
	 * точки (сумма по потокам), {@code maxParallel} — наибольшее число областей в работе одновременно, {@code report} —
	 * стеки потоков при таймауте, {@code maxArea} — ключ самой долгой области ({@code maxAreaNanos}).
	 */
	public record Result(Outcome outcome, Throwable error, int areas, int safepoints, int requests, long pumpNanos,
			long stallNanos, int maxParallel, long nanos, String report, long workNanos, long maxAreaNanos, long maxArea,
			boolean workersStopped) {
		public Result(Outcome outcome, Throwable error, int areas, int safepoints, int requests, long pumpNanos,
				long stallNanos, int maxParallel, long nanos, String report, long workNanos, long maxAreaNanos, long maxArea) {
			this(outcome, error, areas, safepoints, requests, pumpNanos, stallNanos, maxParallel, nanos, report, workNanos,
				maxAreaNanos, maxArea, outcome != Outcome.TIMEOUT);
		}
	}

	/** Поток пула: по классу потока миксины узнают, что код идёт в потоке области, и какой областью он владеет. */
	public static final class Worker extends Thread {
		volatile long area;
		private int areaSize;

		volatile boolean inWork;
		/** Ячейка потока для его владельца (случайность мира на поток); читает и пишет только сам поток. */
		public Object local;
		/** {@code Level.randValue} на поток (случайные позиции в чанке); читает и пишет только сам поток. */
		public int rand = (int) (System.nanoTime() * 0x9E3779B97F4A7C15L >>> 32);
		/** Текущая маска тикающих секций чанка и индекс секции в {@code ServerLevel.tickChunk}; только сам поток. */
		public long tickMask;
		public int tickSectionIdx;
		/**
		 * Ожидание точек безопасности текущей области: мимо замера {@link #recordOrder}.
		 * Обнуляется перед областью; читает и пишет только сам поток.
		 */
		long stalled;
		/**
		 * Тип сущности, которую поток сейчас тикает (для отладочной отправки нарушения), или {@code null}. Пишет только
		 * сам поток; обнуляется перед областью.
		 */
		public Object ticking;
		/** Ячейка потока для спавна (счётчики и памятка попытки, {@code AreaSpawn}); пишет только сам поток. */
		public Object spawn;
		/** Заготовки мобов Carpet {@code lagFreeSpawning} этого потока, по мирам. */
		private java.util.IdentityHashMap<Object, java.util.Map<Object, Object>> precooked;
		/** Экземпляры {@code CollectingNeighborUpdater} этого потока, по мирам. */
		private java.util.IdentityHashMap<Object, Object> neighborUpdaters;
		/** Экземпляры обработчика проводов Alternate Current этого потока, по мирам. */
		private java.util.IdentityHashMap<Object, Object> wireHandlers;

		/** Карта заготовок мобов этого потока для мира; читает и пишет только сам поток. */
		@SuppressWarnings("unchecked")
		public <K, V> java.util.Map<K, V> precooked(Object level) {
			if (precooked == null) precooked = new java.util.IdentityHashMap<>();
			return (java.util.Map<K, V>) precooked.computeIfAbsent(level, k -> new java.util.HashMap<>());
		}

		/** Экземпляр {@code CollectingNeighborUpdater} этого потока для мира; читает и пишет только сам поток. */
		public Object neighborUpdater(Object level) {
			return neighborUpdaters == null ? null : neighborUpdaters.get(level);
		}

		public void neighborUpdater(Object level, Object updater) {
			if (neighborUpdaters == null) neighborUpdaters = new java.util.IdentityHashMap<>();
			neighborUpdaters.put(level, updater);
		}

		/** Экземпляр обработчика проводов этого потока для мира; читает и пишет только сам поток. */
		public Object wireHandler(Object level) {
			return wireHandlers == null ? null : wireHandlers.get(level);
		}

		public void wireHandler(Object level, Object handler) {
			if (wireHandlers == null) wireHandlers = new java.util.IdentityHashMap<>();
			wireHandlers.put(level, handler);
		}

		void forgetLevel(Object level) {
			if (precooked != null) precooked.remove(level);
			if (neighborUpdaters != null) neighborUpdaters.remove(level);
			if (wireHandlers != null) wireHandlers.remove(level);
		}

		void clearPerWorld() {
			if (precooked != null) precooked.clear();
			if (neighborUpdaters != null) neighborUpdaters.clear();
			if (wireHandlers != null) wireHandlers.clear();
		}

		// Памятка чанков потока — как ванильный кэш последних чанков у главного потока, которым поток области не
		// пользуется. Читает и пишет только сам поток. Запись живёт в пределах одной фазы, пока главный поток не
		// трогал мир: сбрасывается после каждой точки безопасности (номер прокачки) и в конце фазы.
		// С ключом areaChunkCache вместо памятки на 4 записи — кэш 64×64 (AreaChunkMemo) с тем же сроком жизни.
		private static final int MEMO = 4;
		private final long[] memoKey = new long[MEMO];
		private final Object[] memoVal = new Object[MEMO];
		private Object memoOwner;
		private int memoSeq;
		/** Кэш чанков (ключ {@code areaChunkCache}); создаётся при первой записи. Только сам поток. */
		private AreaChunkMemo cache;
		/** Кэш {@code ServerLevel.getWorldBorder()} на время фазы (до точки безопасности). Только сам поток. */
		private Object borderLevel;
		private Object borderVal;
		private int borderSeq;
		/** Кэш {@code ServerLevel.canSpawnEntitiesInChunk} на время фазы (до точки безопасности). Только сам поток. */
		private Object spawnableLevel;
		private int spawnableSeq;
		private long[] spawnableKeys;
		private int[] spawnableStamps;
		private byte[] spawnableVals;
		private int spawnableGen;
		/** Фаза потока: по номеру её прокачки памятка узнаёт, что главный поток трогал мир. */
		AreaPhase phase;

		/** Памятка чанка {@code key} хранилища {@code owner} или {@code null}. Только из работы области. */
		public Object chunkMemo(Object owner, long key) {
			if (memoOwner != owner || memoSeq != phase.pumpSeq) return null;
			if (phase.chunkCache) {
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
		public void chunkMemo(Object owner, long key, Object chunk) {
			int seq = phase.pumpSeq;
			if (memoOwner != owner || memoSeq != seq) {
				java.util.Arrays.fill(memoVal, null);
				if (cache != null) cache.clear();
				memoOwner = owner;
				memoSeq = seq;
			}
			if (phase.chunkCache) {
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
		public Object worldBorder(Object level) {
			return borderLevel == level && borderSeq == phase.pumpSeq ? borderVal : null;
		}

		/** Запомнить {@code WorldBorder} уровня до точки безопасности или конца фазы. Только из работы области. */
		public void worldBorder(Object level, Object border) {
			borderLevel = level;
			borderVal = border;
			borderSeq = phase.pumpSeq;
		}

		/**
		 * Кэш {@code ServerLevel.canSpawnEntitiesInChunk}: {@code 0} — промах, {@code 1} — {@code true},
		 * {@code -1} — {@code false}. Только из работы области.
		 */
		public int spawnableGet(Object level, long chunkKey) {
			if (spawnableLevel != level || spawnableSeq != phase.pumpSeq || spawnableStamps == null) return 0;
			int slot = AreaChunkMemo.slot(chunkKey);
			return spawnableStamps[slot] == spawnableGen && spawnableKeys[slot] == chunkKey ? spawnableVals[slot] : 0;
		}

		/** Запомнить результат {@code canSpawnEntitiesInChunk} до точки безопасности или конца фазы. Только из работы области. */
		public void spawnablePut(Object level, long chunkKey, boolean value) {
			int seq = phase.pumpSeq;
			if (spawnableStamps == null) {
				spawnableKeys = new long[AreaChunkMemo.SIZE];
				spawnableStamps = new int[AreaChunkMemo.SIZE];
				spawnableVals = new byte[AreaChunkMemo.SIZE];
				spawnableGen = 1;
				spawnableLevel = level;
				spawnableSeq = seq;
			} else if (spawnableLevel != level || spawnableSeq != seq) {
				if (++spawnableGen == 0) {
					java.util.Arrays.fill(spawnableStamps, 0);
					spawnableGen = 1;
				}
				spawnableLevel = level;
				spawnableSeq = seq;
			}
			int slot = AreaChunkMemo.slot(chunkKey);
			spawnableKeys[slot] = chunkKey;
			spawnableStamps[slot] = spawnableGen;
			spawnableVals[slot] = value ? (byte) 1 : (byte) -1;
		}

		/** Включён ли у фазы потока кэш чанков (ключ {@code areaChunkCache}). */
		public boolean chunkCache() {
			return phase.chunkCache;
		}

		void memoClear() {
			if (memoOwner != null) {
				java.util.Arrays.fill(memoVal, null);
				if (cache != null) cache.clear();
				memoOwner = null;
			}
			borderLevel = null;
			borderVal = null;
			spawnableLevel = null;
		}

		Worker(Runnable r, String name) {
			super(r, name);
			setDaemon(true);
		}

		/** Размер замка фиксируется при выдаче области. */
		public int areaSize() {
			return areaSize;
		}

		/** Область, которой поток сейчас владеет; осмысленно только при {@link #inWork()}. */
		public long area() {
			return area;
		}

		public boolean inWork() {
			return inWork;
		}
	}

	private final HandlersLock handlers;
	private final Object mon;
	/** Встряска ({@link AreaShake}): паузы у границ замков; {@code null} — выключена. */
	private final AreaShake shake;
	/** Номер прокачки точки безопасности; растёт под монитором фазы, читают потоки областей (памятка чанков). */
	private volatile int pumpSeq;
	/**
	 * Кэш чанков потоков вместо памятки на 4 записи (ключ {@code areaChunkCache}). Пишет главный поток под монитором
	 * до фазы; поток области читает после того, как взял область под тем же монитором.
	 */
	private boolean chunkCache;
	private final Worker[] workers;

	// всё ниже — под mon
	private boolean closed;
	private boolean broken;
	private Work work;
	private long[] pending = new long[64];
	private boolean[] taken = new boolean[64];
	private int pendingTotal, pendingLeft, pendingHead;
	private final long[] running;
	private int runningN;
	/** Рабочих внутри работы области (исполняют или остановлены). */
	private int active;
	/** Рабочих, которые сейчас исполняют работу, то есть не остановлены на мониторе фазы. */
	private int executing;
	private final ArrayList<Request> requests = new ArrayList<>();
	private boolean pumping;
	private boolean stop;
	private Throwable failure;
	private int maxParallel;
	private long stallNanos;
	/** Замер фазы: сумма времени работы областей по всем потокам и самая долгая область. Под монитором. */
	private long workNanos, maxAreaNanos, maxArea;
	/** Время каждой области без ожидания точек безопасности (для порядка раздачи), если задано {@link #recordOrder}; под монитором. */
	private it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap orderTimes;
	private boolean serial;
	/** Счётчики кэша чанков потоков с последнего {@link #takeChunkCacheStats}: попадания и промахи. Под монитором. */
	private long cacheHits, cacheMisses;

	/** Фаза со своим замком обработчиков — для тестов; в моде фаза создаётся на {@link HandlersLock#GLOBAL}. */
	public AreaPhase(int threads, String namePrefix) {
		this(threads, namePrefix, new HandlersLock());
	}

	public AreaPhase(int threads, String namePrefix, HandlersLock lock) {
		this(threads, namePrefix, lock, AreaShake.GLOBAL);
	}

	/** То же со своей встряской ({@code null} — без неё): тесты. */
	AreaPhase(int threads, String namePrefix, HandlersLock lock, AreaShake shake) {
		if (threads < 1) throw new IllegalArgumentException("потоков должно быть не меньше одного");
		handlers = lock;
		mon = lock.mon;
		this.shake = shake;
		synchronized (mon) {
			if (lock.waiters != null) throw new IllegalStateException("на этом замке уже есть фаза областей");
			lock.shake = shake;
			lock.waiters = new HandlersLock.Waiters() {
				@Override
				public void parked() {
					executing--;
				}

				@Override
				public void resumed() {
					executing++;
				}
			};
		}
		running = new long[threads];
		workers = new Worker[threads];
		for (int i = 0; i < threads; i++) {
			workers[i] = new Worker(this::loop, namePrefix + i);
			workers[i].phase = this;
			workers[i].start();
		}
	}

	public int threads() {
		return workers.length;
	}

	/**
	 * Раздавать области по одной ({@code true}) или всем свободным потокам. Меняет главный поток: перед фазой или из
	 * {@link Pump}; посреди фазы действует на области, которые ещё не начаты.
	 */
	public void serial(boolean on) {
		synchronized (mon) {
			serial = on;
		}
	}

	/**
	 * Кэш чанков потоков 64×64 ({@link AreaChunkMemo}) вместо памятки на 4 записи. Меняет главный поток вне фазы;
	 * действует с областей, взятых после вызова.
	 */
	public void chunkCache(boolean on) {
		synchronized (mon) {
			chunkCache = on;
		}
	}

	/** Попадания и промахи кэша чанков потоков с прошлого вызова; при выключенном кэше — нули. */
	public record CacheStats(long hits, long misses) {
	}

	/** Счётчики кэша чанков потоков с прошлого вызова (и обнулить). Главный поток. */
	public CacheStats takeChunkCacheStats() {
		synchronized (mon) {
			CacheStats s = new CacheStats(cacheHits, cacheMisses);
			cacheHits = cacheMisses = 0;
			return s;
		}
	}

	/** Фаза сломана (таймаут или исключение) — запускать её больше нельзя. */
	public boolean broken() {
		synchronized (mon) {
			return broken;
		}
	}

	/** Поток области, в котором идёт вызов, или {@code null}. */
	public static Worker currentWorker() {
		return Thread.currentThread() instanceof Worker w && w.inWork ? w : null;
	}

	/**
	 * Записывать время каждой области следующих фаз в {@code into} (до вызова {@link #run} её очищает вызывающий);
	 * {@code null} — не записывать. Главный поток, вне фазы. В записанное время не входит ожидание точки безопасности:
	 * без него столько область держит поток и замок — по нему порядок раздачи ({@link AreaOrder#byTime}).
	 */
	public void recordOrder(it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap into) {
		synchronized (mon) {
			orderTimes = into;
		}
	}

	/**
	 * Отработать области и дождаться барьера. Зовётся главным потоком; он же исполняет {@code pump}. Порядок областей в
	 * списке — порядок раздачи при прочих равных.
	 */
	public Result run(long[] areas, Work areaWork, Pump pump, long timeoutNanos) {
		long start = System.nanoTime();
		long deadline = start + timeoutNanos;
		int safepoints = 0, served = 0;
		long pumpNanos = 0;
		synchronized (mon) {
			if (closed || broken) throw new IllegalStateException("фаза областей " + (closed ? "закрыта" : "сломана"));
			if (work != null) throw new IllegalStateException("фаза областей уже идёт");
			work = areaWork;
			int n = areas.length;
			if (pending.length < n) {
				int cap = Math.max(n, pending.length * 2);
				pending = new long[cap];
				taken = new boolean[cap];
			}
			System.arraycopy(areas, 0, pending, 0, n);
			java.util.Arrays.fill(taken, 0, n, false);
			pendingTotal = n;
			pendingLeft = n;
			pendingHead = 0;
			runningN = 0;
			requests.clear();
			active = executing = maxParallel = 0;
			stallNanos = 0;
			workNanos = maxAreaNanos = maxArea = 0;
			stop = false;
			failure = null;
			mon.notifyAll();
			try {
				while (true) {
					if (!requests.isEmpty() && executing == 0 && !stop) {
						List<Request> batch = List.copyOf(requests);
						requests.clear();
						pumping = true;
						long t = System.nanoTime();
						Throwable err = null;
						handlers.pumpThread = Thread.currentThread();
						try {
							// монитор фазы остаётся у главного потока на всю прокачку: остановленным рабочим он не нужен, а
							// взять общий замок или новую область, пока идёт прокачка, не сможет никто
							pump.run(batch);
						} catch (Throwable e) {
							err = e;
						}
						// главный поток трогал мир: памятки чанков потоков устарели
						pumpSeq++;
						long took = System.nanoTime() - t;
						pumpNanos += took;
						// сторож ловит зависший поток области; прокачку исполняет сам главный поток, и долгая загрузка
						// (генерация чанка — секунды) в срок не засчитывается
						deadline += took;
						safepoints++;
						served += batch.size();
						pumping = false;
						handlers.pumpThread = null;
						handlers.pumpBypass = 0;
						for (Request r : batch) r.done = true;
						executing += batch.size();
						if (err != null) fail(err);
						mon.notifyAll();
						continue;
					}
					if (active == 0 && (stop || pendingLeft == 0)) break;
					long left = deadline - System.nanoTime();
					if (left <= 0) {
						broken = true;
						stop = true;
						String report = stacks();
						mon.notifyAll();
						return new Result(Outcome.TIMEOUT, null, areas.length, safepoints, served, pumpNanos, stallNanos,
							maxParallel, System.nanoTime() - start, report, workNanos, maxAreaNanos, maxArea, false);
					}
					TimeUnit.NANOSECONDS.timedWait(mon, left);
				}
				if (failure != null) {
					broken = true;
					return new Result(Outcome.FAILED, failure, areas.length, safepoints, served, pumpNanos, stallNanos,
						maxParallel, System.nanoTime() - start, null, workNanos, maxAreaNanos, maxArea, true);
				}
				return new Result(Outcome.DONE, null, areas.length, safepoints, served, pumpNanos, stallNanos, maxParallel,
					System.nanoTime() - start, null, workNanos, maxAreaNanos, maxArea, true);
			} catch (InterruptedException e) {
				boolean stopped = active == 0;
				String report = stopped ? null : stacks();
				broken = true;
				stop = true;
				mon.notifyAll();
				Thread.currentThread().interrupt();
				return new Result(Outcome.FAILED, e, areas.length, safepoints, served, pumpNanos, stallNanos, maxParallel,
					System.nanoTime() - start, report, workNanos, maxAreaNanos, maxArea, stopped);
			} finally {
				work = null;
				// конец фазы: между фазами главный поток меняет мир и выгружает чанки — кэши потоков устарели
				pumpSeq++;
			}
		}
	}

	/**
	 * Точка безопасности из работы области: поставить запрос главному потоку и ждать ответа. Возвращает
	 * {@link Request#result}. Если фаза остановлена (ошибка или таймаут) — {@link IllegalStateException}.
	 */
	public Object safepoint(Object what) {
		Worker w = requireWorker();
		AreaShake sh = shake;
		if (sh != null) sh.pause();
		Request r = new Request(w.area, what);
		long t = System.nanoTime();
		synchronized (mon) {
			if (stop) throw new IllegalStateException("фаза областей остановлена");
			requests.add(r);
			executing--;
			mon.notifyAll();
			boolean interrupted = false;
			while (!r.done && !stop) {
				try {
					mon.wait();
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
			long stall = System.nanoTime() - t;
			stallNanos += stall;
			w.stalled += stall;
			if (interrupted) Thread.currentThread().interrupt();
			if (!r.done) {
				// главный поток запрос не обслужил и уже не обслужит: вернуть себе счёт исполняющего и выйти ошибкой
				requests.remove(r);
				executing++;
				throw new IllegalStateException("фаза областей остановлена");
			}
		}
		if (sh != null) sh.pause();
		return r.result;
	}

	/** Взять общий замок обработчиков ({@link HandlersLock}, реентерабельно). */
	public void lockHandlers() {
		handlers.lock();
	}

	public void unlockHandlers() {
		handlers.unlock();
	}

	private Worker requireWorker() {
		Worker w = currentWorker();
		if (w == null) throw new IllegalStateException("вызов не из работы области");
		return w;
	}

	private void fail(Throwable e) {
		if (failure == null) failure = e;
		stop = true;
	}

	private void loop() {
		Worker me = (Worker) Thread.currentThread();
		boolean hasPrev = false;
		long prevArea = 0, prevTook = 0, prevHits = 0, prevMisses = 0;
		Throwable prevErr = null;
		while (true) {
			long area;
			Work w;
			synchronized (mon) {
				if (hasPrev) {
					cacheHits += prevHits;
					cacheMisses += prevMisses;
					workNanos += prevTook;
					if (prevTook > maxAreaNanos) {
						maxAreaNanos = prevTook;
						maxArea = prevArea;
					}
					if (orderTimes != null) orderTimes.put(prevArea, Math.max(0, prevTook - me.stalled));
					boolean releasedLock = handlers.forceRelease(me);
					for (int j = 0; j < runningN; j++) {
						if (running[j] == prevArea) {
							running[j] = running[--runningN];
							break;
						}
					}
					active--;
					executing--;
					if (prevErr != null) fail(prevErr);
					hasPrev = false;
					prevErr = null;
					// будим остальных только если фаза завершена, точка безопасности готова, есть ошибка/снятый замок
					// или есть свободный рабочий, который мог ждать снятия нашего замка 3×3
					boolean done = active == 0 && (stop || pendingLeft == 0);
					boolean safepointReady = !requests.isEmpty() && executing == 0;
					boolean wakeWorkers = !stop && pendingLeft > 0 && active < workers.length - 1;
					if (done || safepointReady || wakeWorkers || releasedLock || failure != null) mon.notifyAll();
				}
				while (true) {
					if (closed) {
						me.memoClear();
						return;
					}
					if (work != null && !stop) {
						int i = pick();
						if (i >= 0) {
							area = pending[i];
							taken[i] = true;
							pendingLeft--;
							if (i == pendingHead) {
								while (pendingHead < pendingTotal && taken[pendingHead]) pendingHead++;
							}
							running[runningN++] = area;
							active++;
							executing++;
							if (runningN > maxParallel) maxParallel = runningN;
							w = work;
							break;
						}
					}
					// конец фазы (областей в очереди не осталось или фаза остановлена): освободить ссылки на чанки и мир до сна
					if (work == null || stop || pendingLeft == 0) me.memoClear();
					try {
						mon.wait();
					} catch (InterruptedException e) {
						// пул живёт до close()
					}
				}
			}
			me.area = area;
			me.areaSize = AreaRuntime.areaSize();
			me.stalled = 0;
			me.ticking = null;
			me.inWork = true;
			Throwable err = null;
			long began = System.nanoTime();
			AreaShake sh = shake;
			try {
				// встряска: область уже взята (её замок 3×3 занят), работа ещё не началась — и в конце, перед отдачей
				if (sh != null) sh.pause();
				w.run(area);
				if (sh != null) sh.pause();
			} catch (Throwable e) {
				err = e;
			}
			long took = System.nanoTime() - began;
			me.inWork = false;
			AreaChunkMemo cache = me.cache;
			long hits = 0, misses = 0;
			if (cache != null) {
				hits = cache.takeHits();
				misses = cache.takeMisses();
			}
			hasPrev = true;
			prevArea = area;
			prevTook = took;
			prevHits = hits;
			prevMisses = misses;
			prevErr = err;
		}
	}

	/** Номер первой области списка, которую можно начать: идёт раздача и её замок 3×3 свободен. Под монитором. */
	private int pick() {
		if (pumping || !requests.isEmpty() || pendingLeft == 0) return -1;
		if (serial && runningN > 0) return -1;
		long[] p = pending, r = running;
		boolean[] t = taken;
		int rn = runningN;
		for (int i = pendingHead, total = pendingTotal; i < total; i++) {
			if (t[i]) continue;
			long a = p[i];
			boolean free = true;
			for (int j = 0; j < rn; j++) {
				if (AreaGrid.conflict(a, r[j])) {
					free = false;
					break;
				}
			}
			if (free) return i;
		}
		return -1;
	}

	private String stacks() {
		StringBuilder sb = new StringBuilder();
		sb.append("в работе областей: ").append(runningN).append(", в очереди: ").append(pendingLeft)
			.append(", запросов точки безопасности: ").append(requests.size()).append(", общий замок: ")
			.append(handlers.ownerName()).append('\n');
		for (Worker w : workers) {
			sb.append(w.getName()).append(w.inWork ? " — область " + AreaGrid.text(w.area) : " — свободен").append(", ")
				.append(w.getState()).append('\n');
			if (!w.inWork) continue;
			for (StackTraceElement e : w.getStackTrace()) sb.append("\tat ").append(e).append('\n');
		}
		return sb.toString();
	}

	/** Удалить ссылки на выгруженный мир из per-worker карт, если фаза не занята и не сломана. */
	void forgetLevel(Object level) {
		if (level == null) return;
		synchronized (mon) {
			if (active != 0 || work != null || broken) return;
			for (Worker w : workers) w.forgetLevel(level);
		}
	}

	@Override
	public void close() {
		synchronized (mon) {
			closed = true;
			stop = true;
			handlers.waiters = null;
			handlers.shake = null;
			for (Worker w : workers) w.clearPerWorld();
			mon.notifyAll();
		}
	}
}
