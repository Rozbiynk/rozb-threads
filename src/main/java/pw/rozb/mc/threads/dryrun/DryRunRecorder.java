package pw.rozb.mc.threads.dryrun;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Сбор сухого прогона (этап 0, п. 0.5): время каждой будущей работы области с привязкой к чанку, по тикам и мирам.
 * Чистая Java: обработчики миксинов передают сюда только числа (номер мира, категорию, координаты чанка).
 *
 * <p><b>Выключено</b> (по умолчанию): обработчик точки читает {@link #on} и сразу зовёт оригинал — больше ничего.
 *
 * <p><b>Своё время без вложенных.</b> У каждого потока свой стек рамок ({@link Frames}): {@link #enter} ставит рамку,
 * {@link Frames#exit()} снимает её и записывает время. Пока работает вложенная точка (сущность внутри тика чанка и
 * т.п.), часы внешней стоят: её время уходит во внутреннюю, и ничего не считается дважды. Потоки независимы — тик
 * сущностей в пуле Async пишет в свой стек и свой буфер.
 *
 * <p><b>Буферы.</b> Запись — в буфер своего потока под его же замком (замок без соперников, кроме сбора в конце тика).
 * В конце тика сервера главный поток забирает буферы всех потоков ({@link #serverTickEnd}), а сжатие в
 * {@link ChunkCostCodec} и расчёт идут в фоновом исполнителе (он обязан быть однопоточным: тики сжимаются по порядку,
 * расчёт — после последнего). Что поток пула допишет после конца тика (спавн Async
 * вне тика), попадёт в следующий тик.
 *
 * <p><b>Фазы</b> ({@link DryRunPoint.Kind#WORLD}, {@link DryRunPoint.Kind#SERVER}) пишет только главный поток.
 */
public final class DryRunRecorder {
	public static final int MAX_WORLDS = 64;
	public static final int MAX_DEPTH = 32;
	public static final int MAX_TICKS = 12_000;
	private static final long M26 = (1L << 26) - 1;

	/** Включён ли сбор. Читается каждым обработчиком; пишет только главный поток в начале и конце тика. */
	public volatile boolean on;

	/**
	 * Где сейчас главный поток (для счётчика загрузок, {@link SyncLoadProbe}): ставят обёртки фаз при идущем сборе, только
	 * главный поток. Рамки чанков ({@link #enter}) точнее и проверяются первыми.
	 */
	public int mainPhase;
	public static final int PHASE_OUTSIDE = 0, PHASE_SERVER = 1, PHASE_WORLD = 2, PHASE_TICK_CHUNKS = 3, PHASE_TRACKER = 4,
		PHASE_CONNECTION = 5;

	private final LongSupplier clock;
	private final Executor background;
	private final ThreadLocal<Frames> local = ThreadLocal.withInitial(this::newFrames);
	private final List<Frames> all = new CopyOnWriteArrayList<>();
	private final List<String> worlds = new ArrayList<>();

	private volatile DryRunSession pending;
	private volatile DryRunSession current;
	private volatile boolean stopRequested;
	/** Что сделать с собранным сеансом (расчёт и файлы); зовётся в фоновом исполнителе. */
	private volatile Consumer<DryRunSession> onCollected = s -> {
	};

	// только главный поток
	private Thread main;
	private int issued;
	private final long[][] worldPhases = new long[MAX_WORLDS][DryRunPoint.WORLD_COUNT];
	private final boolean[] worldTicked = new boolean[MAX_WORLDS];
	private final long[] entitiesStart = new long[MAX_WORLDS];
	private final long[] serverPhases = new long[DryRunPoint.SERVER_COUNT];
	private final long[] phaseCalls = new long[DryRunPoint.COUNT];

	public DryRunRecorder(LongSupplier clock, Executor background) {
		this.clock = clock;
		this.background = background;
	}

	public long now() {
		return clock.getAsLong();
	}

	public void onCollected(Consumer<DryRunSession> c) {
		onCollected = c;
	}

	// ---------- миры ----------

	/** Номер мира по имени (путь измерения); один и тот же на всё время работы сервера. */
	public synchronized int registerWorld(String name) {
		int i = worlds.indexOf(name);
		if (i >= 0) return i;
		if (worlds.size() >= MAX_WORLDS) return MAX_WORLDS - 1;
		worlds.add(name);
		return worlds.size() - 1;
	}

	public synchronized List<String> worldNames() {
		return List.copyOf(worlds);
	}

	// ---------- рамки ----------

	/** Стек рамок и буфер одного потока. */
	public final class Frames {
		private final int[] world = new int[MAX_DEPTH];
		private final int[] cat = new int[MAX_DEPTH];
		private final int[] cx = new int[MAX_DEPTH];
		private final int[] cz = new int[MAX_DEPTH];
		private final int[] point = new int[MAX_DEPTH];
		private final long[] resume = new long[MAX_DEPTH];
		private final long[] accum = new long[MAX_DEPTH];
		private int depth;
		private int overflow;
		// под замком this
		private LongLongMap map = new LongLongMap(1024);
		private long records;
		private final long[] points = new long[DryRunPoint.COUNT];

		/** Снять рамку: своё время (без вложенных) — в буфер, часы внешней рамки пошли снова. */
		public void exit() {
			if (overflow > 0) {
				overflow--;
				return;
			}
			if (depth == 0) return;
			long t = clock.getAsLong();
			int d = --depth;
			long self = accum[d] + (t - resume[d]);
			synchronized (this) {
				map.add(key(world[d], cat[d], cx[d], cz[d]), Math.max(0, self));
				records++;
				points[point[d]]++;
			}
			if (d > 0) resume[d - 1] = t;
		}
	}

	private Frames newFrames() {
		Frames f = new Frames();
		all.add(f);
		return f;
	}

	/**
	 * Поставить рамку: работа категории {@code cat} в чанке ({@code cx}, {@code cz}) мира {@code world}. Вызывать только
	 * при {@link #on}; снимать — {@link Frames#exit()} в {@code finally}, даже если сбор за это время выключили.
	 */
	public Frames enter(int world, int cat, int cx, int cz, DryRunPoint p) {
		Frames f = local.get();
		if (f.depth == MAX_DEPTH) {
			f.overflow++;
			return f;
		}
		long t = clock.getAsLong();
		int d = f.depth;
		if (d > 0) f.accum[d - 1] += t - f.resume[d - 1];
		f.world[d] = world;
		f.cat[d] = cat;
		f.cx[d] = cx;
		f.cz[d] = cz;
		f.point[d] = p.ordinal();
		f.resume[d] = t;
		f.accum[d] = 0;
		f.depth = d + 1;
		return f;
	}

	/**
	 * Верхняя рамка потока как ключ {@link #key} с миром 0 (категория и чанк — {@link #keyCat}, {@link #keyX}, {@link #keyZ});
	 * рамки нет — {@code -1}. Для счётчика загрузок.
	 */
	public long topFrame() {
		Frames f = local.get();
		int d = f.depth;
		if (d == 0) return -1;
		return key(0, f.cat[d - 1], f.cx[d - 1], f.cz[d - 1]);
	}

	/** Войти в фазу главного потока (при идущем сборе); вернуть прежнюю для {@link #phaseExit}. */
	public int phaseEnter(int phase) {
		if (!isMain()) return -1;
		int prev = mainPhase;
		mainPhase = phase;
		return prev;
	}

	public void phaseExit(int prev) {
		if (prev >= 0 && isMain()) mainPhase = prev;
	}

	static long key(int world, int cat, int cx, int cz) {
		return ((long) world << 56) | ((long) cat << 52) | (((long) cx & M26) << 26) | ((long) cz & M26);
	}

	static int keyWorld(long k) {
		return (int) (k >>> 56);
	}

	static int keyCat(long k) {
		return (int) ((k >>> 52) & 0xF);
	}

	static int keyX(long k) {
		return (int) (((k >>> 26) & M26) << 38 >> 38);
	}

	static int keyZ(long k) {
		return (int) ((k & M26) << 38 >> 38);
	}

	// ---------- фазы (главный поток) ----------

	private boolean isMain() {
		return Thread.currentThread() == main;
	}

	/** Начало тика мира: обнуляет отметку начала фазы сущностей. */
	public void worldStart(int world) {
		if (!isMain()) return;
		worldTicked[world] = true;
		entitiesStart[world] = 0;
	}

	/** Прибавить время фазы мира или сервера. Чужой поток — пропуск (фазы — часы главного потока). */
	public void phase(int world, DryRunPoint p, long nanos) {
		if (!isMain()) return;
		phaseCalls[p.ordinal()]++;
		if (p.kind() == DryRunPoint.Kind.WORLD) worldPhases[world][p.slot()] += Math.max(0, nanos);
		else if (p.kind() == DryRunPoint.Kind.SERVER) serverPhases[p.slot()] += Math.max(0, nanos);
	}

	/** Отметка «entities» в профайлере тика мира — начало фазы сущностей. */
	public void entitiesMark(int world) {
		if (isMain()) entitiesStart[world] = clock.getAsLong();
	}

	/** Начало {@code tickBlockEntities}: конец фазы сущностей (если её начало отмечено). */
	public void entitiesEnd(int world, long t) {
		if (!isMain() || entitiesStart[world] == 0) return;
		phase(world, DryRunPoint.ENTITIES, t - entitiesStart[world]);
		entitiesStart[world] = 0;
	}

	// ---------- тик сервера и сеанс ----------

	/**
	 * Начало тика сервера (главный поток). Если ждёт запуск — сеанс начинается с этого тика. Возвращает, идёт ли сбор.
	 */
	public boolean serverTickStart() {
		DryRunSession p = pending;
		if (p != null && current == null) {
			pending = null;
			main = Thread.currentThread();
			drainAll(); // выбросить, что накопилось до запуска
			for (long[] a : worldPhases) Arrays.fill(a, 0);
			Arrays.fill(worldTicked, false);
			Arrays.fill(serverPhases, 0);
			Arrays.fill(phaseCalls, 0);
			issued = 0;
			stopRequested = false;
			current = p;
			p.begin(System.currentTimeMillis());
			mainPhase = PHASE_OUTSIDE;
			if (p.syncLoads() != null) SyncLoadProbe.attach(p.syncLoads(), this, main);
			on = true;
		}
		return on;
	}

	/** Конец тика сервера (главный поток): забрать буферы и фазы тика, проверить, не пора ли закончить. */
	public void serverTickEnd(long serverNanos) {
		DryRunSession s = current;
		if (!on || s == null || !isMain()) return;
		phase(0, DryRunPoint.SERVER_TICK, serverNanos);
		Drained d = drainAll();
		List<RawWorld> ws = new ArrayList<>();
		for (int w = 0; w < MAX_WORLDS; w++) {
			if (!worldTicked[w]) continue;
			ws.add(new RawWorld(w, worldPhases[w].clone()));
			Arrays.fill(worldPhases[w], 0);
			worldTicked[w] = false;
		}
		long[] pts = d.points;
		for (int i = 0; i < DryRunPoint.COUNT; i++) pts[i] += phaseCalls[i];
		Arrays.fill(phaseCalls, 0);
		RawTick raw = new RawTick(issued++, serverPhases.clone(), ws, d.maps, d.records, pts);
		Arrays.fill(serverPhases, 0);
		if (s.syncLoads() != null) SyncLoadProbe.endTick(s.syncLoads());
		background.execute(() -> s.encode(raw));
		String reason = null;
		if (stopRequested) reason = "остановлен командой";
		else if (issued >= s.targetTicks()) reason = "собрано заданное число тиков";
		else if (s.bytes() > s.byteBudget()) reason = "кончилась память под данные (" + s.byteBudget() / (1 << 20) + " МБ)";
		if (reason != null) finish(s, reason);
	}

	private void finish(DryRunSession s, String reason) {
		on = false;
		current = null;
		if (s.syncLoads() != null) SyncLoadProbe.detach();
		s.collected(reason, System.currentTimeMillis());
		Consumer<DryRunSession> c = onCollected;
		// исполнитель однопоточный: расчёт встанет в очередь после сжатия всех тиков
		background.execute(() -> c.accept(s));
	}

	record Drained(List<LongLongMap> maps, long records, long[] points) {
	}

	private Drained drainAll() {
		List<LongLongMap> maps = new ArrayList<>(all.size());
		long records = 0;
		long[] points = new long[DryRunPoint.COUNT];
		for (Frames f : all) {
			LongLongMap m;
			synchronized (f) {
				m = f.map;
				if (m.size() == 0 && f.records == 0) continue;
				f.map = new LongLongMap(Math.max(1024, m.size()));
				records += f.records;
				f.records = 0;
				for (int i = 0; i < DryRunPoint.COUNT; i++) {
					points[i] += f.points[i];
					f.points[i] = 0;
				}
			}
			if (m.size() > 0) maps.add(m);
		}
		return new Drained(maps, records, points);
	}

	/** Фазы мира за тик (без записей чанков). */
	record RawWorld(int world, long[] phases) {
	}

	/** Тик, как его забрал главный поток: сжимает фоновый исполнитель. */
	record RawTick(int index, long[] serverPhases, List<RawWorld> worlds, List<LongLongMap> maps, long records,
			long[] points) {
	}

	/** Запросить запуск: начнётся с ближайшего тика сервера. Ошибка — текст причины, иначе null. */
	public synchronized String start(DryRunSession s) {
		if (current != null || on) return "сбор уже идёт";
		if (pending != null) return "запуск уже ждёт начала тика";
		pending = s;
		return null;
	}

	/** Остановить: идёт сбор — закончить на ближайшем конце тика и посчитать собранное; ждёт запуск — отменить. */
	public synchronized String stop() {
		if (pending != null) {
			pending = null;
			return "запуск отменён";
		}
		if (current == null) return null;
		stopRequested = true;
		return "сбор закончится на конце тика, дальше расчёт";
	}

	/** Сеанс, который собирается сейчас, иначе ждущий запуска, иначе null. */
	public DryRunSession active() {
		DryRunSession c = current;
		return c != null ? c : pending;
	}
}
