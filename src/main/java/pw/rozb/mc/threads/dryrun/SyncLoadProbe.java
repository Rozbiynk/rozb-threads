package pw.rozb.mc.threads.dryrun;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Сторона счётчика загрузок, которую зовут миксины {@code DryRunSyncLoad*}: стек вызовов {@code getChunk} главного потока
 * и признаки медленного пути. Чистая Java: статус чанка приходит числом ({@link SyncLoadStats#ST_FULL} и т. д.).
 *
 * <p><b>Главный поток.</b> HEAD {@code getChunk} кладёт кадр (координаты, статус, {@code load}); пока кадр наверху,
 * {@code runDistanceManagerUpdates} ставит признак «тикет» ({@link #ticket()}), а {@code managedBlock} с ещё не готовым
 * условием — «ожидание» со временем ({@link #blockEnter}, {@link #blockExit}). RETURN снимает кадр: были признаки или
 * {@code load=false} вернул {@code null} — событие в {@link SyncLoadStats}. Быстрый путь (кэш на 4 чанка Lithium, готовое
 * будущее holder) ни одного признака не ставит и событием не становится. Вызов {@code getChunk} изнутри ожидания другого
 * (задачи очереди чанков) — контекст {@link SyncLoadStats#CTX_NESTED}.
 *
 * <p><b>Другие потоки</b> (пул Async, свои потоки модов): миксин сам проверяет, готов ли чанк в holder (как
 * {@code tryGetChunk} Async), и неготовый передаёт в {@link #offMiss}. Время ожидания такого потока меряется по будущему,
 * которое главный поток создал для него в {@code getChunkFutureMainThread} ({@link #mainFuture}).
 *
 * <p>Выключено ({@link #stats} {@code null}) — обработчики выходят после одного чтения поля.
 */
public final class SyncLoadProbe {
	/** Куда писать; {@code null} — счётчик выключен. Ставит и снимает главный поток в начале и конце сбора. */
	public static volatile SyncLoadStats stats;
	private static volatile Thread main;
	private static DryRunRecorder rec;

	static final int MAX_DEPTH = 32;
	static final int F_TICKET = 1, F_BLOCKED = 2, F_BLOCKING = 4;
	// стек кадров getChunk — только главный поток
	private static int depth, overflow;
	private static final int[] fx = new int[MAX_DEPTH], fz = new int[MAX_DEPTH], fst = new int[MAX_DEPTH],
		flags = new int[MAX_DEPTH];
	private static final boolean[] fload = new boolean[MAX_DEPTH];
	private static final long[] ft0 = new long[MAX_DEPTH];
	private static long mainCalls;
	private static final LongAdder offCalls = new LongAdder();
	/** Неготовые запросы потоков пула с {@code load=true}: ключ чанка и статуса → время запроса. */
	private static final ConcurrentHashMap<Long, Long> pendingOff = new ConcurrentHashMap<>();

	private SyncLoadProbe() {
	}

	/** Начало сбора (главный поток). */
	static void attach(SyncLoadStats s, DryRunRecorder recorder, Thread mainThread) {
		rec = recorder;
		main = mainThread;
		depth = overflow = 0;
		mainCalls = 0;
		offCalls.reset();
		pendingOff.clear();
		stats = s;
	}

	/** Конец сбора (главный поток). */
	static void detach() {
		stats = null;
		pendingOff.clear();
		depth = overflow = 0;
	}

	/** Конец тика (главный поток, сбор идёт): вызовы за тик и сброс кадров, оставшихся от исключения. */
	static void endTick(SyncLoadStats s) {
		long off = offCalls.sumThenReset();
		s.endTick(mainCalls, off);
		mainCalls = 0;
		depth = overflow = 0;
	}

	public static boolean isMain() {
		return Thread.currentThread() == main;
	}

	public static int depth() {
		return depth;
	}

	// ---------- главный поток ----------

	public static void head(int x, int z, int status, boolean load) {
		mainCalls++;
		if (depth == MAX_DEPTH) {
			overflow++;
			return;
		}
		int d = depth++;
		fx[d] = x;
		fz[d] = z;
		fst[d] = status;
		fload[d] = load;
		flags[d] = 0;
		ft0[d] = 0;
	}

	/** {@code runDistanceManagerUpdates} внутри {@code getChunk}: holder не было — поставлен тикет. */
	public static void ticket() {
		if (depth == 0) return;
		int d = depth - 1;
		if ((flags[d] & F_BLOCKING) != 0) return; // прокачка очереди внутри ожидания — не наш тикет
		flags[d] |= F_TICKET;
		if (ft0[d] == 0) ft0[d] = rec.now();
	}

	/**
	 * Вход в {@code managedBlock}. {@code alreadyDone} — условие уже выполнено (ванильный {@code getChunk} зовёт ожидание
	 * всегда): такое не считается. Возвращает номер кадра, {@code -1} — ожидание вне {@code getChunk}, {@code -2} — не
	 * считать.
	 */
	public static int blockEnter(boolean alreadyDone, boolean chunkQueue) {
		if (alreadyDone) return -2;
		if (depth == 0) return chunkQueue ? -1 : -2;
		int d = depth - 1;
		if ((flags[d] & F_BLOCKING) != 0) return -2;
		flags[d] |= F_BLOCKING;
		if (ft0[d] == 0) ft0[d] = rec.now();
		return d;
	}

	public static void blockExit(int d, long ns) {
		SyncLoadStats s = stats;
		if (s == null) return;
		if (d == -1) {
			s.outsideWait(context(true)[0], ns);
			return;
		}
		if (d < 0 || d >= depth) return;
		flags[d] = (flags[d] & ~F_BLOCKING) | F_BLOCKED;
	}

	/** RETURN {@code getChunk} на главном потоке. */
	public static void ret(boolean resultNull) {
		if (overflow > 0) {
			overflow--;
			return;
		}
		if (depth == 0) return;
		int d = --depth;
		int fl = flags[d];
		boolean load = fload[d];
		int outcome;
		if ((fl & F_TICKET) != 0) outcome = SyncLoadStats.OUT_TICKET;
		else if ((fl & F_BLOCKED) != 0) outcome = SyncLoadStats.OUT_WAIT;
		else if (resultNull && !load) outcome = SyncLoadStats.OUT_NULL;
		else return;
		SyncLoadStats s = stats;
		if (s == null) return;
		long ns = ft0[d] == 0 ? 0 : rec.now() - ft0[d];
		int[] c = d > 0 ? new int[] {SyncLoadStats.CTX_NESTED, 0, 0, 0} : context(true);
		List<String> frames = s.wantStack(load ? SyncLoadStats.G_LOAD : SyncLoadStats.G_PROBE) ? stack() : null;
		s.event(true, load, fst[d], c[0], outcome, (fl & F_BLOCKED) != 0, ns, c[1] != 0, c[2], c[3], fx[d], fz[d], frames);
	}

	// ---------- другие потоки ----------

	public static void offCall() {
		offCalls.increment();
	}

	/** Поток не главный, готового чанка нет. */
	public static void offMiss(int x, int z, int status, boolean load) {
		SyncLoadStats s = stats;
		if (s == null) return;
		int[] c = context(false);
		List<String> frames = s.wantStack(SyncLoadStats.G_OFF) ? stack() : null;
		s.event(false, load, status, c[0], SyncLoadStats.OUT_OFF_MISS, false, -1, c[1] != 0, c[2], c[3], x, z, frames);
		if (load) pendingOff.put(key(x, z, status), rec.now());
	}

	/**
	 * Главный поток создал будущее чанка вне своего {@code getChunk} (задача потока пула Async, {@code getChunkFuture}): если
	 * этого чанка ждёт поток пула — время его ожидания досчитается, когда будущее завершится (или Async его отменит).
	 */
	public static void mainFuture(int x, int z, int status, CompletableFuture<?> f) {
		SyncLoadStats s = stats;
		if (s == null || f == null) return;
		Long t0 = pendingOff.remove(key(x, z, status));
		if (t0 == null) return;
		DryRunRecorder r = rec;
		if (f.isDone()) s.offWait(r.now() - t0);
		else f.whenComplete((v, e) -> s.offWait(r.now() - t0));
	}

	static long key(int x, int z, int status) {
		return ((long) x << 34) ^ ((long) (z & 0x3FFFFFFF) << 2) ^ status;
	}

	// ---------- контекст и стек ----------

	/** [контекст, есть позиция, чанк x, чанк z] по верхней рамке сухого прогона этого потока или фазе главного потока. */
	static int[] context(boolean isMain) {
		long top = rec.topFrame();
		if (top >= 0) {
			return new int[] {DryRunRecorder.keyCat(top), 1, DryRunRecorder.keyX(top), DryRunRecorder.keyZ(top)};
		}
		if (!isMain) return new int[] {SyncLoadStats.CTX_OTHER_THREAD, 0, 0, 0};
		int ctx = switch (rec.mainPhase) {
			case DryRunRecorder.PHASE_WORLD -> SyncLoadStats.CTX_WORLD;
			case DryRunRecorder.PHASE_TICK_CHUNKS -> SyncLoadStats.CTX_TICK_CHUNKS;
			case DryRunRecorder.PHASE_TRACKER -> SyncLoadStats.CTX_TRACKER;
			case DryRunRecorder.PHASE_CONNECTION -> SyncLoadStats.CTX_CONNECTION;
			case DryRunRecorder.PHASE_SERVER -> SyncLoadStats.CTX_SERVER;
			default -> SyncLoadStats.CTX_OUTSIDE;
		};
		return new int[] {ctx, 0, 0, 0};
	}

	static final int STACK_FRAMES = 10;
	private static final StackWalker WALKER = StackWalker.getInstance();

	/**
	 * Кадры выше {@code ServerChunkCache.getChunk} (простое имя класса и метод), до {@link #STACK_FRAMES}. Нет такого кадра —
	 * кадры выше своих классов.
	 */
	static List<String> stack() {
		return WALKER.walk(st -> {
			List<StackWalker.StackFrame> all = st.limit(64).toList();
			int from = -1;
			for (int i = 0; i < all.size(); i++) {
				StackWalker.StackFrame f = all.get(i);
				if (f.getMethodName().equals("getChunk") && f.getClassName().endsWith(".ServerChunkCache")) {
					from = i + 1; // ближайший: у вложенного вызова — свой getChunk, не внешний
					break;
				}
			}
			if (from < 0) {
				from = 0;
				while (from < all.size() && isOwn(all.get(from).getClassName())) from++;
			}
			List<String> out = new ArrayList<>(STACK_FRAMES);
			for (int i = from; i < all.size() && out.size() < STACK_FRAMES; i++) {
				StackWalker.StackFrame f = all.get(i);
				String cn = f.getClassName();
				out.add(cn.substring(cn.lastIndexOf('.') + 1) + "." + f.getMethodName());
			}
			return out;
		});
	}

	private static boolean isOwn(String cls) {
		return cls.startsWith("pw.rozb.mc.threads.") || cls.startsWith("java.");
	}
}
