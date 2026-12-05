package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.maps.AreaMap;
import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.PhaseTimer;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsConfig;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.mixin.tracker.TrackerChunkMapAccess;
import pw.rozb.mc.threads.mixin.tracker.TrackerDebugSyncAccess;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;
import pw.rozb.mc.threads.vmpfix.FarSyncCheck;
import pw.rozb.mc.threads.vmpfix.VmpFixes;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

/**
 * Фаза трекера одного мира (этап 1) поверх трекера VMP ({@code NearbyEntityTracking.tick0}, версия
 * {@value TrackerRuntime#VMP_VERSION}). Главный поток остаётся хозяином тика: он делает шаг 0, раздаёт пулу шаги и
 * ждёт их на своём барьере; после фазы всё снова однопоточно. Порядок работы VMP: staging (новые трекеры, 200 тиков
 * проверяют всех игроков мира), обновление {@code areaMap}, цикл по игрокам, {@code updatePosition}.
 *
 * <p>Шаг 0 (главный): порт начала {@code tick0} — выпуск отработавших трекеров из staging в {@code areaMap};
 * обновление {@code areaMap} у сдвинувшихся трекеров; номера
 * трекеров зоны в массивах фазы, флаг «трекер сдвинулся» ({@code isPositionUpdated}); списки игроков.
 *
 * <p>Шаг 1 (пул): по игрокам — всё, что цикл VMP делает по игроку, но <b>только чтением</b>: зона игрока
 * ({@code areaMap.getObjectsInRange}), разница с его набором, и для пар, где кто-то сдвинулся, — видимость по формуле
 * {@code TrackedEntity.updatePlayer} (расстояние по XZ ≤ min(дальность трекера, прорисовка игрока × 16) и
 * {@code broadcastToPlayer}) против {@code seenBy}; итог — список действий игрока ({@link PlayerActions}) в порядке
 * VMP. Там же для каждого встреченного трекера зоны — в зоне ли тика сущностей его чанк. По трекерам staging — смена
 * секции и зона тика сущностей, а в режиме {@code compute} ещё и у каких игроков мира видимость разошлась с
 * {@code seenBy}. Ничего общего шаг не меняет: наборы игроков, {@code seenBy}, поля трекеров и позиции VMP остаются
 * как были, поэтому при ошибке или таймауте тик доделывается исходным путём VMP с этого места.
 *
 * <p>Режим {@code compute}: главный проигрывает staging (циклы VMP, {@code updatePlayer} — только парам с расхождением,
 * у VMP он зовётся на всех игроков, но при совпадении ничего не делает) и списки игроков в порядке цикла VMP: «убрать»
 * — {@code removePlayer} и правка набора; «обработать» — при первой встрече трекера за тик {@code tryTick}, если чанк в
 * зоне тика сущностей, и {@code updatePlayer} при расхождении; затем {@code updatePosition} в порядке первой встречи.
 * Все изменения трекеров и все пакеты — на главном потоке.
 *
 * <p>Режим {@code full} : после шага 1 главный применяет правки наборов игроков и позиции
 * VMP игроков, собирает трекеры к тику и пары по трекерам; шаг 2 (пул, по трекерам) — трекеры staging целиком (их
 * {@code updatePlayers}, {@code tryTick}) и {@code tryTick} трекеров зоны; шаг 3 (пул, по трекерам) —
 * {@code removePlayer}/{@code updatePlayer} пар трекера в порядке игроков; шаг 4 (главный) — {@code updatePosition}.
 * На каждом шаге трекер и его {@code ServerEntity} принадлежат одному потоку, шаги разделены барьером. Рамки и
 * сущности polymer ({@link TrackerRuntime#mainOnly}) — на главном после барьера своего шага.
 *
 * <p>Исправление {@code fixes.vmpFarSync} ({@link #farSync}): к условию «тикать трекер» везде, где оно есть (шаг 1 —
 * {@link #slotOf} и {@code Staging.position}; проигрывание, тик в пуле, {@code full}, исходный путь), добавлено «вне
 * зоны, есть зрители и позиция у клиентов отстала» — с {@code needsSync}, как у миксина VMP {@code VmpFarSyncMixin}.
 * «Отстала» для трекеров зоны считает шаг 1 (только чтение, {@link TrackerReplay#RANGE_FAR}), «есть зрители» и отметку
 * {@code needsSync} — поток, который трекер тикает; у трекеров staging всё — на месте тика, после правки зрителей.
 */
public final class TrackerPhase {
	private static final long STAGING_LIFETIME = 200L;
	private static volatile MethodHandle stagedTracker, stagedTickAdded;

	private final TrackerNearbyAccess acc;
	private final ServerLevel level;
	private final ChunkMap chunkMap;
	private final String phAll, phPar, phSeq, phWait, phMainWork, phCheck, phStaging, phStep0, phCollect, phMap, phReplay;
	private final TrackerCheck check;

	// массивы фазы; после ошибки или таймаута рабочий мог остаться с ними — тогда фаза их больше не трогает
	private ChunkMap.TrackedEntity[] slots = new ChunkMap.TrackedEntity[256];
	private boolean[] trackerMoved = new boolean[256];
	private boolean[] mainOnly = new boolean[256];
	private int[] effRange = new int[256];
	/**
	 * Чанк трекера в зоне тика сущностей ({@code handleTracker} VMP) — {@code TrackerReplay.RANGE_*}: 0 — ещё не
	 * считано, 1 — да, 2 — нет, 3 — нет, а позиция у клиентов отстала (только с {@link #farSync}). Считают рабочие шага
	 * 1 при первой встрече трекера, читает главный поток после барьера; 4 («вне зоны, дотикан») пишет поток, тикавший
	 * трекер.
	 */
	private byte[] tickRange = new byte[256];
	/**
	 * {@code fixes.vmpFarSync} («Б»): трекер вне зоны тика сущностей со зрителями, чья позиция у
	 * клиентов отстала от серверной, тоже тикается — с {@code needsSync} ({@link FarSyncCheck}). Читается в начале тика.
	 */
	private boolean farSync;
	private int[] seen = new int[256];
	private int[] order = new int[256];
	private int slotCount;
	private ServerPlayer[] players = new ServerPlayer[16];
	@SuppressWarnings("unchecked")
	private ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity>[] sets = new ReferenceLinkedOpenHashSet[16];
	private PlayerActions[] acts = new PlayerActions[0];
	/** Шаг 1: вес игрока (размер набора VMP) и порядок раздачи — тяжёлые первыми ({@link StepOrder}). */
	private int[] playerWeight = new int[16], playerOrder = new int[16];
	private final StepOrder stepOrder = new StepOrder();
	private int playerCount;
	private int epoch;
	private ChunkMap.DistanceManager dm;
	private AreaMap<ChunkMap.TrackedEntity> areaMap;
	/** Данные staging текущей фазы; после отказа заменяются новыми (зависший рабочий мог остаться со старыми). */
	private Staging st = new Staging();
	/** Режим full в этом тике: рабочие шага 1 сами отмечают трекеры зоны, встреченные хоть одним игроком. */
	private boolean markSeen;
	/**
	 * Тик трекеров в пуле (compute): {@link #mainOnly} считает шаг 1 при первой встрече трекера ({@link #slotOf}), а не
	 * шаг 0 у всех — признак нужен только встреченным (их и тикает пул), а у каждой сущности он стоит двух-трёх промахов
	 * кэша (поля и списки polymer).
	 */
	private boolean lazyMainOnly;
	/** Рабочие шага 1 бросают работу (таймаут: главный уже доделывает тик сам). */
	private volatile boolean abort;
	private boolean abandoned;
	/** Пар в прошлом тике (сумма размеров наборов игроков) — для порога «мало работы». */
	private int prevPairs = Integer.MAX_VALUE;
	private int[] tickList = new int[256];
	// режим full: пары по трекерам
	private int[] pairSlot = new int[256], pairPlayer = new int[256];
	private byte[] pairKind = new byte[256];
	private int pairCount;
	private int[] bucketStart = new int[257];
	private int[] bucketSlots = new int[256];
	private int[] sortedPlayer = new int[256];
	private byte[] sortedKind = new byte[256];
	/**
	 * Таймеры параллельного тика (в {@link PhaseTimer} — {@code трекер.*}). {@code трекер.staging} вложен в два других:
	 * выпуск из staging идёт внутри {@code трекер.шаг0}, циклы staging режима compute — внутри
	 * {@code трекер.проигрывание}; складывать staging с ними нельзя (так их и мерили в решении 52, значения сравнимы с
	 * прежними замерами). Таймер пишется только в тиках, где его часть шла: иначе нули занижали бы среднее.
	 */
	private long parNanos, waitNanos, stagingNanos, step0Nanos, replayNanos;
	/** Время главного потока в своей доле шагов пула (без ожидания барьера) — {@code трекер.главный}. */
	private long mainWorkNanos;
	/** Части шага 0 на главном потоке (путь с пулом): сбор номеров из карты VMP и обновление карты у сменивших чанк. */
	private long collectNanos, mapNanos;
	/** В этом тике шаг 0 шёл с пулом (мерились {@link #collectNanos}, {@link #mapNanos}); шло проигрывание compute. */
	private boolean step0Pooled, replayed;

	// ---- compute с тиком трекеров в пуле: ключ конфига "trackerPool" или свойство JVM (TrackerRuntime.poolTick)
	/** Опыт для стенда с ботами: пакеты тика в пуле уходят прямо из рабочего потока, без буфера (порядок с парами не соблюдён). */
	private static final boolean POOL_SEND_DIRECT = Boolean.getBoolean("rozb.threads.tracker.poolSendDirect");
	/**
	 * Фаза, у которой сейчас идёт шаг «тик трекеров» (миры тикают по очереди), — для главного потока как участника шага;
	 * рабочие пула решают по своим полям ({@link SendRoute}). null — рассылка главного идёт как обычно.
	 */
	private static volatile TrackerPhase pooling;
	private static boolean poolTickLogged;
	private final SendBuffer sendBuf = new SendBuffer();
	/** Главный поток как участник шага (пул зовёт задачи и на нём): номер трекера, чей тик идёт; -1 — никакой. */
	private Thread poolMain;
	private int mainSendSlot = -1;
	/** Итог тика трекера в пуле: 0 — не тикал (тикает главный), 1 — сделан целиком, 2 — упал посреди (пакеты в буфере). */
	private byte[] pooled = new byte[256];
	/** Шаг 0 в пуле: чанк трекера из карты VMP и чанк по текущей позиции сущности. */
	private long[] oldPos = new long[256], newPos = new long[256];
	/** Шаг 0 в пуле: трекеры, сменившие чанк (отмечают рабочие, читает главный после барьера). */
	private final ChunkMarks step0Moved = new ChunkMarks();
	private static boolean rawLogged;
	/** Первая встреча трекера главным потоком при проигрывании (в этом режиме {@link #seen} уже отметил шаг 1). */
	private int[] met = new int[256];
	private int pooledN;
	private int[] stagedTickList = new int[64];
	private int pooledStagedN;
	private Object mainSendOwner;
	private final java.util.concurrent.atomic.AtomicReference<Throwable> poolError = new java.util.concurrent.atomic.AtomicReference<>();
	private volatile String poolErrorThread;

	TrackerPhase(TrackerHost host, ServerLevel level, ChunkMap chunkMap) {
		this.acc = (TrackerNearbyAccess) host;
		this.level = level;
		this.chunkMap = chunkMap;
		String dim = level.dimension().identifier().getPath();
		phAll = "трекер " + dim;
		phPar = "трекер.параллельно " + dim;
		phSeq = "трекер.последовательно " + dim;
		phWait = "трекер.ожидание " + dim;
		phMainWork = "трекер.главный " + dim;
		phCheck = "трекер.проверка " + dim;
		phStaging = "трекер.staging " + dim;
		phStep0 = "трекер.шаг0 " + dim;
		phCollect = "трекер.шаг0.сбор " + dim;
		phMap = "трекер.шаг0.карта " + dim;
		phReplay = "трекер.проигрывание " + dim;
		check = new TrackerCheck(acc, level, chunkMap);
	}

	/** Один тик фазы мира: главный поток. */
	void tick(ChunkMap.DistanceManager dm, Runnable vmp) {
		if (!TrackerRuntime.observed()) {
			vmp.run();
			return;
		}
		farSync = VmpFixes.farSyncOn();
		// исходный путь VMP выпускает из staging сам — учёту призраков VMP перед ним нужен снимок staging
		Runnable original = () -> {
			if (!checkBroken) guardCheck(check::beforeOriginal);
			vmp.run();
		};
		TrackerStats stats = TrackerRuntime.stats();
		// мир без игроков (Энд, пустые измерения): работы там нет — ни счёта, ни замера, ни строк в /threads
		boolean busy = !level.players().isEmpty();
		if (busy) stats.tick();
		boolean doCheck = !checkBroken && check.due(TrackerRuntime.strict());
		if (doCheck) doCheck = guardCheck(check::prepare);
		PhaseTimer timer = ThreadsState.timer();
		long t0 = timer.now();
		parNanos = waitNanos = mainWorkNanos = stagingNanos = step0Nanos = replayNanos = collectNanos = mapNanos = 0;
		step0Pooled = replayed = false;
		boolean parallel = false;
		try {
			if (TrackerRuntime.parallelAllowed() && !abandoned) {
				if (acc.rozbThreads$playerTrackers().isEmpty()) {
					original.run(); // игроков в мире нет — цикл VMP пустой, остаётся только staging
				} else if (prevPairs < TrackerRuntime.MIN_PAIRS) {
					stats.small();
					original.run();
				} else {
					parallel = true;
					progress = Progress.NONE;
					try {
						parallelTick(dm);
					} catch (Throwable e) {
						ownError(e, dm, original);
					}
				}
			} else if (TrackerRuntime.anyQuarantined()) {
				sequentialTick(dm, TrackerRuntime::quarantined);
			} else {
				original.run();
			}
		} finally {
			long all = timer.now() - t0;
			if (busy) timer.record(phAll, all);
			if (busy) pw.rozb.mc.threads.debugreport.DebugReporter.phase(pw.rozb.mc.threads.debugreport.TickStats.Phase.TRACKER, all);
			if (parallel && busy) {
				timer.record(phPar, parNanos);
				timer.record(phWait, waitNanos);
				timer.record(phMainWork, mainWorkNanos);
				timer.record(phSeq, all - parNanos);
				timer.record(phStaging, stagingNanos);
				timer.record(phStep0, step0Nanos);
				if (step0Pooled) {
					timer.record(phCollect, collectNanos);
					timer.record(phMap, mapNanos);
				}
				if (replayed) timer.record(phReplay, replayNanos);
			}
			prevPairs = countPairs();
			forgetPlayers();
		}
		if (!stats.typesKnown()) guardCheck(this::recordTypes);
		if (!checkBroken) guardCheck(check::afterPhase);
		if (doCheck && !checkBroken) {
			long c0 = timer.now();
			TrackerCheck.Result[] r = new TrackerCheck.Result[1];
			if (guardCheck(() -> r[0] = check.run())) {
				if (busy) timer.record(phCheck, timer.now() - c0);
				check.report(r[0], TrackerRuntime.strict()); // strict: исключение о нарушениях — намеренно, его печатает VMP
			}
		}
	}

	/** Где была фаза, когда наш код на главном потоке бросил исключение. */
	private enum Progress {
		/** Шаг 0 не закончен: могли быть выпущены трекеры staging и частично обновлён {@code areaMap}. */
		NONE,
		/** Шаг 0 закончен; дальше — шаг 1, проигрывание или слияние. */
		STEP0
	}

	private Progress progress = Progress.NONE;
	/** Учёт и проверка инвариантов сами упали (не нарушение, а ошибка нашего кода) — больше не зовутся. */
	private boolean checkBroken;

	/**
	 * Учёт и проверка инвариантов — вспомогательное: их собственная ошибка (отражение, неожиданный класс) не должна каждый
	 * тик улетать в {@code catch Throwable} VMP. Один раз в лог со стеком, дальше проверка не идёт.
	 */
	private boolean guardCheck(Runnable r) {
		try {
			r.run();
			return true;
		} catch (RuntimeException | LinkageError e) {
			checkBroken = true;
			RozbThreads.LOG.error("Фаза трекера: ошибка в учёте или проверке инвариантов — проверка выключена до перезапуска", e);
			ThreadsState.violations().record("трекер: ошибка проверки инвариантов");
			return false;
		}
	}

	/**
	 * Исключение нашего кода на главном потоке в параллельной фазе (шаг 0, проигрывание, слияние; ошибки пула сюда не
	 * доходят — их разбирает сам пул). Один раз в лог со стеком, этап выключается до перезапуска, тик доделывается:
	 * <ul>
	 *   <li>шаг 0 не закончен — исходный {@code tick0} VMP целиком. Тронуто только то, что VMP делает и сам и что он
	 *       повторит без вреда: счётчик staging (лишний +1 — трекер выйдет из staging на тик раньше), выпуск из staging
	 *       (оставшееся выпустит VMP), обновление {@code areaMap} (идемпотентно: сверяет чанк с запомненным);</li>
	 *   <li>шаг 0 закончен — исходный путь повторять нельзя: VMP второй раз увеличил бы счётчик и прогнал бы staging, а
	 *       позиции VMP части игроков уже обновлены (у них «не сдвинулся», и пары, где сдвинулся только игрок, VMP бы не
	 *       перепроверил — невидимые пары до следующего движения). Поэтому: staging целиком ещё раз (все игроки мира,
	 *       {@code updatePlayer} идемпотентен), порт цикла VMP с «сдвинулись все» (каждая пара зоны перепроверяется по
	 *       формуле — недоделанные смены видимости доводятся), затем снятие призраков: игрок в {@code seenBy}, а трекера
	 *       нет в его наборе VMP (в {@code full} — снятые из наборов при слиянии, но не применённые парами) — для них
	 *       {@code removePlayer}. После этого наборы VMP = зоны, {@code seenBy} = формула, вечных призраков и невидимых
	 *       пар нет. Цена — лишний {@code sendChanges} у части трекеров (сдвиг ритма их пакетов на тик).</li>
	 * </ul>
	 * Если и это бросит исключение — оно уходит в {@code catch} VMP, как ошибка исходного кода.
	 */
	private void ownError(Throwable e, ChunkMap.DistanceManager dm, Runnable original) {
		abort = true;
		abandoned = true;
		Progress at = progress;
		if (TrackerRuntime.stats().state() == TrackerStats.State.FAILED) {
			// этап уже выключен (отказ шага пула в этом же тике) — fail() второй раз не пишет, стек терять нельзя
			RozbThreads.LOG.error("Фаза трекера: ещё одна ошибка на главном потоке, пока тик доделывался после отказа", e);
		}
		TrackerRuntime.fail("ошибка на главном потоке в фазе (" + (at == Progress.NONE ? "шаг 0" : "проигрывание или слияние")
			+ ")", e, Thread.currentThread().getName());
		if (at == Progress.NONE) {
			st = new Staging();
			original.run();
			return;
		}
		Predicate<ChunkMap.TrackedEntity> skip = TrackerRuntime.anyQuarantined() ? TrackerRuntime::quarantined : null;
		// тик трекеров уже прошёл в пуле — их пакеты отправить до повторного sendChanges исходного пути
		if (pooledN > 0 || pooledStagedN > 0) {
			try {
				flushPooled();
			} catch (Throwable e2) {
				RozbThreads.LOG.error("Фаза трекера: отправка буфера пакетов после отказа тоже упала", e2);
			}
		}
		// ошибка между шагом 0 и барьером шага 1 — секции staging не досчитаны, считает главный поток
		Staging sg = st.positioned ? st : st.recounted();
		st = new Staging();
		sg.sequential(skip);
		sequentialLoop(dm, skip, true);
		ghostSweep(skip);
	}

	/** Игрок в {@code seenBy} трекера зоны, а трекера нет в его наборе VMP — снять пару (после {@link #ownError}). */
	private void ghostSweep(Predicate<ChunkMap.TrackedEntity> skip) {
		var pt = acc.rozbThreads$playerTrackers();
		for (ChunkMap.TrackedEntity t : acc.rozbThreads$tracker2ChunkPos().keySet().toArray(new ChunkMap.TrackedEntity[0])) {
			if (skip != null && skip.test(t)) continue;
			for (ServerPlayerConnection c : ((TrackerSlot) t).rozbThreads$seenBy().toArray(new ServerPlayerConnection[0])) {
				ServerPlayer p = c.getPlayer();
				ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> set = p == null ? null : pt.get(p);
				if (set != null && !set.contains(t)) t.removePlayer(p);
			}
		}
	}

	/**
	 * После тика фаза не держит игроков: иначе последние вышедшие ({@code ServerPlayer} с соединением) жили бы в
	 * массивах фазы до следующего параллельного тика, а в пустом мире — без срока.
	 */
	private void forgetPlayers() {
		Arrays.fill(players, 0, Math.min(playerCount, players.length), null);
		Arrays.fill(sets, 0, Math.min(playerCount, sets.length), null);
		playerCount = 0;
		st.forgetPlayers();
	}

	private int countPairs() {
		int n = 0;
		for (ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> s : acc.rozbThreads$playerTrackers().values()) n += s.size();
		return n;
	}

	/** Реальные типы {@code entityMap} и {@code seenBy} (зависят от порядка миксинов Async, VMP, Lithium) — один раз в лог. */
	private void recordTypes() {
		var em = ((TrackerChunkMapAccess) chunkMap).rozbThreads$entityMap();
		String seenBy = "";
		for (ChunkMap.TrackedEntity t : em.values()) {
			seenBy = ((TrackerSlot) t).rozbThreads$seenBy().getClass().getName();
			break;
		}
		if (seenBy.isEmpty()) return;
		String emType = em.getClass().getName();
		TrackerRuntime.stats().types(emType, seenBy);
		RozbThreads.LOG.info("Фаза трекера: типы полей — ChunkMap.entityMap: {}, TrackedEntity.seenBy: {}, "
			+ "ServerLevel.players: {}", emType, seenBy, level.players().getClass().getName());
	}

	// ---------------------------------------------------------------- staging (порт tickStaging VMP)

	static ChunkMap.TrackedEntity stagedTracker(Object rec) {
		try {
			if (stagedTracker == null) initHandles(rec);
			return (ChunkMap.TrackedEntity) (Object) stagedTracker.invokeExact(rec);
		} catch (Throwable e) {
			throw new IllegalStateException("не прочитать запись staging VMP", e);
		}
	}

	private static long stagedTickAdded(Object rec) {
		try {
			if (stagedTickAdded == null) initHandles(rec);
			return (long) stagedTickAdded.invokeExact(rec);
		} catch (Throwable e) {
			throw new IllegalStateException("не прочитать запись staging VMP", e);
		}
	}

	/** Закрытая запись VMP {@code StagedTracker}: её методы {@code tracker()} и {@code tickAdded()} — через отражение, один раз. */
	private static synchronized void initHandles(Object rec) throws ReflectiveOperationException {
		if (stagedTracker != null && stagedTickAdded != null) return;
		Method mt = rec.getClass().getDeclaredMethod("tracker");
		Method ma = rec.getClass().getDeclaredMethod("tickAdded");
		mt.setAccessible(true);
		ma.setAccessible(true);
		MethodHandles.Lookup l = MethodHandles.lookup();
		stagedTickAdded = l.unreflect(ma).asType(MethodType.methodType(long.class, Object.class));
		stagedTracker = l.unreflect(mt).asType(MethodType.methodType(Object.class, Object.class));
	}

	/** Staging одной фазы: трекеры в порядке VMP и всё, что про них посчитано (порт {@code tickStaging}). */
	private final class Staging {
		// staging: трекеры в порядке VMP, смена секции, новая секция, зона тика; игроки мира; расхождения по игрокам
		private ChunkMap.TrackedEntity[] staged = new ChunkMap.TrackedEntity[64];
		private boolean[] stChanged = new boolean[64], stInRange = new boolean[64], stMainOnly = new boolean[64], stTicked = new boolean[64];
		private byte[] stPooled = new byte[64];
		private SectionPos[] stSection = new SectionPos[64];
		private int[][] stFlips = new int[64][];
		private int[] stFlipN = new int[64];
		private int stagedN, prevStagedN;
		private List<ServerPlayer> worldPlayers = List.of();
		private ServerPlayer[] stPlayers = new ServerPlayer[16];
		private double[] stPlayerX = new double[16], stPlayerZ = new double[16];
		private int[] stPlayerView = new int[16];
		private ServerGamePacketListenerImpl[] stPlayerConn = new ServerGamePacketListenerImpl[16];
		private int stPlayerN;
		/** Секции всех трекеров посчитаны ({@link #position}): шаг 1 дошёл до барьера или считал главный поток. */
		private boolean positioned;

		/**
		 * Начало {@code tickStaging} (главный): счётчик тиков VMP, выпуск отработавших 200 тиков в {@code areaMap};
		 * оставшиеся — в массив по порядку VMP. Трекеров не трогает; их секции считает {@link #position}.
		 */
		private void release(boolean full) {
			long now = acc.rozbThreads$ticks().incrementAndGet();
			ObjectLinkedOpenHashSet<?> st = acc.rozbThreads$stagingTrackers();
			for (ObjectListIterator<?> it = st.iterator(); it.hasNext(); ) {
				Object rec = it.next();
				if (now - stagedTickAdded(rec) < STAGING_LIFETIME) break;
				it.remove();
				ChunkMap.TrackedEntity t = stagedTracker(rec);
				acc.rozbThreads$addEntityTrackerAreaMap(t);
				if (!checkBroken) check.released(t);
			}
			worldPlayers = level.players();
			int np = worldPlayers.size();
			if (stPlayers.length < np) {
				int nc = Math.max(np, stPlayers.length * 2);
				stPlayers = new ServerPlayer[nc];
				stPlayerX = new double[nc];
				stPlayerZ = new double[nc];
				stPlayerView = new int[nc];
				stPlayerConn = new ServerGamePacketListenerImpl[nc];
			}
			stPlayerN = 0;
			IThreadedAnvilChunkStorage tacs = (IThreadedAnvilChunkStorage) chunkMap;
			for (ServerPlayer p : worldPlayers) {
				stPlayers[stPlayerN] = p;
				Vec3 pos = p.position();
				stPlayerX[stPlayerN] = pos.x;
				stPlayerZ[stPlayerN] = pos.z;
				stPlayerView[stPlayerN] = tacs.invokeGetViewDistance(p) * 16;
				stPlayerConn[stPlayerN] = p.connection;
				stPlayerN++;
			}
			int n = st.size();
			if (staged.length < n) {
				int c = Math.max(n, staged.length * 2);
				staged = Arrays.copyOf(staged, c);
				stChanged = Arrays.copyOf(stChanged, c);
				stInRange = Arrays.copyOf(stInRange, c);
				stMainOnly = Arrays.copyOf(stMainOnly, c);
				stTicked = Arrays.copyOf(stTicked, c);
				stPooled = Arrays.copyOf(stPooled, c);
				stSection = Arrays.copyOf(stSection, c);
				stFlips = Arrays.copyOf(stFlips, c);
				stFlipN = Arrays.copyOf(stFlipN, c);
			}
			int i = 0;
			for (Object rec : st) {
				ChunkMap.TrackedEntity t = stagedTracker(rec);
				staged[i] = t;
				stMainOnly[i] = full && TrackerRuntime.mainOnly(((TrackerSlot) t).rozbThreads$entity());
				stPooled[i] = 0;
				stTicked[i] = false;
				stFlipN[i] = 0;
				i++;
			}
			if (i < prevStagedN) {
				Arrays.fill(staged, i, prevStagedN, null);
				Arrays.fill(stSection, i, prevStagedN, null);
			}
			stagedN = i;
			prevStagedN = i;
			positioned = false;
		}

		/**
		 * Новая секция трекера staging, сменилась ли она и в зоне ли тика сущностей её чанк — то, что {@code tickStaging}
		 * VMP считает в начале своего цикла. Только чтение: рабочий шага 1 или главный поток. Секцию трекера staging
		 * ({@code lastSectionPos}) до проигрывания никто не меняет, позицию сущности — тоже (фаза идёт после тика
		 * сущностей), уровни чанков — см. {@link TrackerPhase#inTickingRange(int)}.
		 */
		private void position(int i) {
			ChunkMap.TrackedEntity t = staged[i];
			SectionPos was = ((IThreadedAnvilChunkStorageEntityTracker) t).getTrackedSection();
			SectionPos now = SectionPos.of(((TrackerSlot) t).rozbThreads$entity());
			stSection[i] = now;
			stChanged[i] = !Objects.equals(was, now);
			stInRange[i] = dm.inEntityTickingRange(ChunkPos.pack(now.x(), now.z()));
		}

		/**
		 * Тикать ли трекер staging — условие {@code tickStaging} VMP: секция сменилась или чанк в зоне тика; с
		 * {@link #farSync} — ещё «вне зоны, есть зрители и позиция у клиентов отстала» (тогда {@code needsSync}), в том
		 * числе при смене секции. Зовёт поток, который тикает трекер, после правки его зрителей ({@code updatePlayers}),
		 * как миксин VMP: зрители и отправленная позиция берутся те, что будут у {@code tryTick}.
		 */
		private boolean tickDue(int i) {
			if (stInRange[i]) return true;
			boolean far = farSync && FarSyncCheck.markIfDue(staged[i]);
			return far || stChanged[i];
		}

		/** Секции всех трекеров staging — на главном потоке (исходный путь без пула). */
		private void positionAll() {
			for (int i = 0; i < stagedN; i++) position(i);
			positioned = true;
		}

		/**
		 * Копия для исходного пути после отказа: те же трекеры, секции пересчитаны главным потоком в свои массивы. В
		 * массивы этого staging ещё может писать не дошедший до барьера рабочий шага 1 — после того как исходный путь
		 * сменит трекеру секцию, он записал бы «секция не менялась» посреди цикла.
		 */
		private Staging recounted() {
			Staging r = new Staging();
			int c = Math.max(stagedN, 1);
			r.staged = Arrays.copyOf(staged, c);
			r.stChanged = new boolean[c];
			r.stInRange = new boolean[c];
			r.stMainOnly = new boolean[c];
			r.stSection = new SectionPos[c];
			r.stFlips = new int[c][];
			r.stFlipN = new int[c];
			r.stagedN = stagedN;
			r.worldPlayers = worldPlayers;
			r.positionAll();
			return r;
		}

		private void forgetPlayers() {
			int n = Math.min(stPlayerN, stPlayers.length);
			Arrays.fill(stPlayers, 0, n, null);
			Arrays.fill(stPlayerConn, 0, n, null);
			stPlayerN = 0;
			worldPlayers = List.of();
		}

		/** Шаг 1, compute (рабочий, только чтение): у каких игроков мира видимость трекера staging разошлась с {@code seenBy}. */
		private void compute(int i) {
			ChunkMap.TrackedEntity t = staged[i];
			TrackerSlot ts = (TrackerSlot) t;
			Entity e = ts.rozbThreads$entity();
			if (lazyMainOnly) stMainOnly[i] = TrackerRuntime.mainOnly(e);
			Set<?> seenBy = ts.rozbThreads$seenBy();
			boolean emptySeen = seenBy.isEmpty();
			int range = ((IThreadedAnvilChunkStorageEntityTracker) t).invokeGetMaxTrackDistance();
			Vec3 ep = e.position();
			double ex = ep.x, ez = ep.z;
			int[] out = stFlips[i];
			int n = 0;
			ServerPlayer[] ps = stPlayers;
			double[] pxArr = stPlayerX, pzArr = stPlayerZ;
			int[] pvArr = stPlayerView;
			ServerGamePacketListenerImpl[] pcArr = stPlayerConn;
			for (int p = 0, np = stPlayerN; p < np; p++) {
				ServerPlayer player = ps[p];
				if (player == e) continue;
				double dx = pxArr[p] - ex, dz = pzArr[p] - ez;
				double d = Math.min(range, pvArr[p]);
				boolean inDist = dx * dx + dz * dz <= d * d;
				if (!inDist) {
					if (emptySeen || !seenBy.contains(pcArr[p])) continue;
				} else {
					boolean vis = e.broadcastToPlayer(player);
					boolean have = !emptySeen && seenBy.contains(pcArr[p]);
					if (vis == have) continue;
				}
				if (out == null || n == out.length) out = out == null ? new int[4] : Arrays.copyOf(out, n * 2);
				out[n++] = p;
			}
			stFlips[i] = out;
			stFlipN[i] = n;
		}

		/** Расхождения трекера staging — {@code updatePlayer} по порядку игроков мира (остальные вызовы VMP пустые). */
		private void applyStagedFlips(int i) {
			ChunkMap.TrackedEntity t = staged[i];
			int[] f = stFlips[i];
			for (int k = 0, n = stFlipN[i]; k < n; k++) t.updatePlayer(stPlayers[f[k]]);
			stFlipN[i] = 0;
		}

		/** Режим compute (главный): циклы {@code tickStaging} в порядке VMP по расхождениям из шага 1. */
		private int replay() {
			int ticked = 0;
			for (int i = 0; i < stagedN; i++) {
				ChunkMap.TrackedEntity t = staged[i];
				if (stChanged[i]) {
					applyStagedFlips(i);
					((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
				}
				if (tickDue(i)) {
					((EntityTrackerExtension) t).tryTick();
					ticked++;
				}
			}
			for (int i = 0; i < stagedN; i++) applyStagedFlips(i);
			return ticked;
		}

		/** Режим compute с тиком в пуле: трекеры staging, оттикавшие в пуле, отправляют буфер в том же порядке VMP. */
		private int replayPooled(boolean anyQuarantined) {
			int ticked = 0;
			int base = slotCount;
			for (int i = 0; i < stagedN; i++) {
				ChunkMap.TrackedEntity t = staged[i];
				if (anyQuarantined && TrackerRuntime.quarantined(t)) continue;
				if (stPooled[i] != 0) {
					int s = base + i;
					if (!sendBuf.empty(s)) sendBuf.flush(s, t, TrackerPhase::sendBuffered);
					if (stTicked[i]) ticked++;
					continue;
				}
				if (stChanged[i]) {
					applyStagedFlips(i);
					((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
				}
				if (tickDue(i)) {
					((EntityTrackerExtension) t).tryTick();
					ticked++;
				}
			}
			for (int i = 0; i < stagedN; i++) {
				if (anyQuarantined && TrackerRuntime.quarantined(staged[i])) continue;
				applyStagedFlips(i);
			}
			return ticked;
		}

		/** Один трекер staging целиком, как в VMP (полный {@code updatePlayers}): режим full и исходный путь. */
		private void task(int i) {
			ChunkMap.TrackedEntity t = staged[i];
			if (stChanged[i]) {
				t.updatePlayers(worldPlayers);
				((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
			}
			if (tickDue(i)) ((EntityTrackerExtension) t).tryTick();
			t.updatePlayers(worldPlayers);
		}

		/** Исходный путь staging после {@link #release}: оба цикла VMP с полным {@code updatePlayers}; {@code skip} — карантин. */
		private void sequential(Predicate<ChunkMap.TrackedEntity> skip) {
			for (int i = 0; i < stagedN; i++) {
				ChunkMap.TrackedEntity t = staged[i];
				if (skip != null && skip.test(t)) continue;
				if (stChanged[i]) {
					t.updatePlayers(worldPlayers);
					((IThreadedAnvilChunkStorageEntityTracker) t).setTrackedSection(stSection[i]);
				}
				if (tickDue(i)) ((EntityTrackerExtension) t).tryTick();
			}
			for (int i = 0; i < stagedN; i++) {
				if (skip == null || !skip.test(staged[i])) staged[i].updatePlayers(worldPlayers);
			}
		}
	}

	// ---------------------------------------------------------------- шаг 0

	/**
	 * Меньше трекеров — обход шага 0 идёт на главном потоке: будить пул дороже. Свойство JVM стенда — чтобы сценарий с
	 * парой сотен сущностей (эталон {@code tracker-same.py}) шёл путём с пулом.
	 */
	private static final int STEP0_PARALLEL_FROM = Math.max(0, Integer.getInteger("rozb.threads.tracker.step0From", 2048));
	private static final int STEP0_CHUNK = 256;

	/**
	 * Шаг 0 — как начало {@code tick0} VMP; номера трекеров зоны для шагов 1–3. Обход (позиции сущностей, номера,
	 * признаки) — в пуле при {@link TrackerRuntime#poolStep0()} и от {@link #STEP0_PARALLEL_FROM} трекеров, иначе на
	 * главном потоке. Возвращает false, если шаг пула «позиции» не дошёл до барьера: позиции досчитаны на главном
	 * потоке, карта VMP обновлена, тик надо доделать исходным путём.
	 *
	 * <p>В пуле записи карты VMP не собираются на главном потоке: рабочие берут куски ячеек её таблицы ({@link RawTable}),
	 * номер трекера в фазе — номер ячейки (номера с дырами: {@link #slotCount} — длина таблицы, пустые номера ничем не
	 * отмечены и ни в один список не попадают). Тождественность прежнему пути: те же записи (таблица — их хранилище, ключа
	 * {@code null} нет); номер трекера — только метка внутри фазы, порядок вызовов по номерам нигде не задаётся (проигрывание
	 * идёт по спискам игроков, тик в пуле — с буфером); карта VMP и {@code AreaMap} обновляются в порядке итератора карты,
	 * как у VMP.
	 */
	private boolean step0(ChunkMap.DistanceManager dm, boolean full, boolean poolTick, TrackerPool pool, long timeout) {
		this.dm = dm;
		acc.rozbThreads$ticketManager(dm);
		long s0 = System.nanoTime();
		st.release(full);
		stagingNanos += System.nanoTime() - s0;
		areaMap = acc.rozbThreads$areaMap();
		epoch = TrackerRuntime.nextEpoch();
		Reference2LongOpenHashMap<ChunkMap.TrackedEntity> t2c = acc.rozbThreads$tracker2ChunkPos();
		int n = 0;
		boolean ok = true;
		if (TrackerRuntime.poolStep0() && t2c.size() >= STEP0_PARALLEL_FROM) {
			// чтение позиции каждой сущности (промахи кэша на тысячах объектов) — по потокам пула: оно ничего общего не
			// меняет, каждый номер пишет один поток; карту VMP и AreaMap после барьера меняет главный, только у сменивших чанк
			step0Pooled = true;
			final int ep = epoch;
			// «только главный» шаг 0 считает лишь для full; при тике в пуле — шаг 1 у встреченных трекеров (slotOf)
			final boolean keepMain = full;
			long c0 = System.nanoTime();
			final boolean raw = RawTable.usable(t2c);
			final Object[] keys;
			final long[] vals;
			if (raw) {
				// пулу раздаются ячейки таблицы карты VMP как есть (RawTable): номер трекера в фазе — номер его ячейки,
				// сбора записей на главном потоке нет; пустые ячейки рабочие пропускают
				keys = RawTable.keys(t2c);
				vals = RawTable.values(t2c);
				n = keys.length - 1;
				ensureSlots(n);
			} else {
				if (!rawLogged) {
					rawLogged = true;
					RozbThreads.LOG.warn("Фаза трекера: таблица tracker2ChunkPos не читается напрямую ({}) — записи шага 0 "
						+ "собирает главный поток", RawTable.problem().isEmpty() ? t2c.getClass().getName() : RawTable.problem());
				}
				keys = null;
				vals = null;
				ensureSlots(t2c.size());
				for (Iterator<Reference2LongMap.Entry<ChunkMap.TrackedEntity>> it = t2c.reference2LongEntrySet().iterator(); it.hasNext(); ) {
					Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
					slots[n] = e.getKey();
					oldPos[n] = e.getLongValue();
					n++;
				}
			}
			final ChunkMarks moved = step0Moved;
			moved.reset(n, STEP0_CHUNK);
			collectNanos += System.nanoTime() - c0;
			TrackerPool.StepResult r = runStep(pool, PoolSteps.Kind.STEP0, "s0 позиции", n, STEP0_CHUNK, i -> {
				ChunkMap.TrackedEntity t;
				long was;
				if (raw) {
					t = (ChunkMap.TrackedEntity) keys[i];
					slots[i] = t;
					if (t == null) {
						mainOnly[i] = false;
						pooled[i] = 0;
						return;
					}
					was = vals[i];
				} else {
					t = slots[i];
					was = oldPos[i];
				}
				long now = step0One(t, i, ep, keepMain);
				newPos[i] = now;
				if (now != was) moved.mark(i);
			}, timeout);
			if (r.outcome() != TrackerPool.Outcome.DONE) {
				ok = false;
				if (r.outcome() == TrackerPool.Outcome.TIMEOUT) {
					RozbThreads.LOG.error("Фаза трекера: рабочий поток не дошёл до барьера шага 0 за {} мс, стеки пула:\n{}",
						TrackerRuntime.TIMEOUT_MS, pool.stacks());
					TrackerRuntime.fail("таймаут барьера шага 0 (позиции)", null, null);
				} else {
					TrackerRuntime.fail("ошибка в шаге 0 (позиции)", r.error(), r.errorThread());
				}
				// чтение позиций ничего общего не меняет и повторяемо, карта VMP до барьера не менялась: обновить её
				// обходом VMP на главном потоке
				updateMapAll(t2c);
			} else {
				long m0 = System.nanoTime();
				// карта VMP — в порядке её итератора, как у VMP: ячейки таблицы — по убыванию номера, собранные записи —
				// по возрастанию (RawTable)
				if (raw) {
					for (int c = moved.chunks() - 1; c >= 0; c--) {
						for (int k = moved.count(c) - 1; k >= 0; k--) {
							int i = moved.at(c, k);
							ChunkMap.TrackedEntity t = slots[i];
							if (keys[i] != t) throw new IllegalStateException("таблица tracker2ChunkPos сменилась посреди шага 0");
							long pos = newPos[i];
							areaMap.update(t, ChunkPos.getX(pos), ChunkPos.getZ(pos), acc.rozbThreads$getChunkViewDistance(t));
							vals[i] = pos; // то же, что setValue записи итератора у VMP
						}
					}
				} else {
					for (int c = 0, cn = moved.chunks(); c < cn; c++) {
						for (int k = 0, kn = moved.count(c); k < kn; k++) {
							int i = moved.at(c, k);
							ChunkMap.TrackedEntity t = slots[i];
							long pos = newPos[i];
							areaMap.update(t, ChunkPos.getX(pos), ChunkPos.getZ(pos), acc.rozbThreads$getChunkViewDistance(t));
							t2c.put(t, pos);
						}
					}
				}
				mapNanos += System.nanoTime() - m0;
			}
		} else {
			ensureSlots(t2c.size());
			for (Iterator<Reference2LongMap.Entry<ChunkMap.TrackedEntity>> it = t2c.reference2LongEntrySet().iterator(); it.hasNext(); ) {
				Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
				ChunkMap.TrackedEntity t = e.getKey();
				Entity entity = ((TrackerSlot) t).rozbThreads$entity();
				ChunkPos pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(entity);
				if (pos.pack() != e.getLongValue()) {
					areaMap.update(t, pos.x(), pos.z(), acc.rozbThreads$getChunkViewDistance(t));
					e.setValue(pos.pack());
				}
				((TrackerSlot) t).rozbThreads$slot(epoch, n);
				slots[n] = t;
				trackerMoved[n] = ((EntityTrackerExtension) t).isPositionUpdated();
				effRange[n] = 0;
				tickRange[n] = 0;
				mainOnly[n] = full && TrackerRuntime.mainOnly(entity);
				pooled[n] = 0;
				n++;
			}
		}
		slotCount = n;
		Reference2ReferenceLinkedOpenHashMap<ServerPlayer, ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity>> pt =
			acc.rozbThreads$playerTrackers();
		ensurePlayers(pt.size());
		int p = 0;
		for (var e : pt.reference2ReferenceEntrySet()) {
			players[p] = e.getKey();
			sets[p] = e.getValue();
			p++;
		}
		playerCount = p;
		progress = Progress.STEP0;
		return ok;
	}

	/**
	 * Обход шага 0 для одного трекера (поток пула): номер в фазе, «сдвинулся» VMP, сброс признаков; возвращает чанк по
	 * текущей позиции сущности. Общего не меняет, кроме номера фазы в самом трекере (его пишет только этот поток).
	 */
	private long step0One(ChunkMap.TrackedEntity t, int i, int ep, boolean keepMain) {
		Entity entity = ((TrackerSlot) t).rozbThreads$entity();
		long pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(entity).pack();
		((TrackerSlot) t).rozbThreads$slot(ep, i);
		trackerMoved[i] = ((EntityTrackerExtension) t).isPositionUpdated();
		effRange[i] = 0;
		tickRange[i] = 0;
		mainOnly[i] = keepMain && TrackerRuntime.mainOnly(entity);
		pooled[i] = 0;
		return pos;
	}

	/** Обновление карты VMP у сменивших чанк — обходом карты, как в {@code tick0} VMP (главный поток). */
	private void updateMapAll(Reference2LongOpenHashMap<ChunkMap.TrackedEntity> t2c) {
		for (Iterator<Reference2LongMap.Entry<ChunkMap.TrackedEntity>> it = t2c.reference2LongEntrySet().iterator(); it.hasNext(); ) {
			Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
			ChunkPos pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(((TrackerSlot) e.getKey()).rozbThreads$entity());
			if (pos.pack() != e.getLongValue()) {
				areaMap.update(e.getKey(), pos.x(), pos.z(), acc.rozbThreads$getChunkViewDistance(e.getKey()));
				e.setValue(pos.pack());
			}
		}
	}

	private void ensureSlots(int n) {
		if (slots.length >= n) return;
		int c = Math.max(n, slots.length * 2);
		slots = Arrays.copyOf(slots, c);
		trackerMoved = Arrays.copyOf(trackerMoved, c);
		mainOnly = Arrays.copyOf(mainOnly, c);
		effRange = Arrays.copyOf(effRange, c);
		tickRange = Arrays.copyOf(tickRange, c);
		pooled = Arrays.copyOf(pooled, c);
		oldPos = Arrays.copyOf(oldPos, c);
		newPos = Arrays.copyOf(newPos, c);
		met = Arrays.copyOf(met, c);
		sendBuf.ensure(c);
		seen = Arrays.copyOf(seen, c);
		order = Arrays.copyOf(order, c);
		tickList = Arrays.copyOf(tickList, c);
		bucketStart = Arrays.copyOf(bucketStart, c + 1);
		bucketSlots = Arrays.copyOf(bucketSlots, c);
	}

	private void ensurePlayers(int n) {
		if (players.length < n) {
			int c = Math.max(n, players.length * 2);
			players = Arrays.copyOf(players, c);
			sets = Arrays.copyOf(sets, c);
		}
		if (playerOrder.length < n) {
			int c = Math.max(n, playerOrder.length * 2);
			playerWeight = new int[c];
			playerOrder = new int[c];
		}
		if (acts.length < n) {
			int old = acts.length;
			acts = Arrays.copyOf(acts, Math.max(n, old * 2));
			for (int i = old; i < acts.length; i++) acts[i] = new PlayerActions();
		}
	}

	// ---------------------------------------------------------------- шаг 1 (рабочие потоки, только чтение)

	private void computePlayer(int p) {
		ServerPlayer player = players[p];
		ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> set = sets[p];
		PlayerActions a = acts[p];
		a.clear();
		Set<ChunkMap.TrackedEntity> current = areaMap.getObjectsInRange(
			TrackerNearbyAccess.rozbThreads$getEntityChunkPos(player).pack());
		boolean moved = ((ServerPlayerEntityExtension) player).vmpTracking$isPositionUpdated();
		a.moved(moved);
		Vec3 pp = player.position();
		int view = ((IThreadedAnvilChunkStorage) chunkMap).invokeGetViewDistance(player) * 16;
		ServerGamePacketListenerImpl conn = player.connection;
		int guard = 0;
		for (ObjectListIterator<ChunkMap.TrackedEntity> it = set.iterator(); it.hasNext(); ) {
			ChunkMap.TrackedEntity t = it.next();
			if ((++guard & 255) == 0 && abort) throw new CancellationException("фаза трекера отменена");
			if (current.contains(t)) {
				int s = slotOf(t);
				a.handle(s, false, needUpdate(t, s, player, pp, view, conn, moved));
			} else {
				a.remove(t);
			}
		}
		for (ChunkMap.TrackedEntity t : current) {
			if ((++guard & 255) == 0 && abort) throw new CancellationException("фаза трекера отменена");
			if (set.contains(t)) continue;
			int s = slotOf(t);
			a.handle(s, true, needUpdate(t, s, player, pp, view, conn, moved));
		}
	}

	private int slotOf(ChunkMap.TrackedEntity t) {
		int s = ((TrackerSlot) t).rozbThreads$slot(epoch);
		if (s < 0) throw new IllegalStateException("трекер из зоны VMP без номера фазы (areaMap и tracker2ChunkPos разошлись)");
		// гонка безвредна: все пишут одно значение; сначала чтение — общая строка кэша почти не пишется
		if (markSeen && seen[s] != epoch) {
			seen[s] = epoch;
			// «только главный» — тем же потоком после отметки: главный читает его после барьера только у отмеченных. Двое,
			// встретившие трекер разом, считают одно и то же (сущности в фазе никто не меняет) — гонка безвредна
			if (lazyMainOnly) mainOnly[s] = TrackerRuntime.mainOnly(((TrackerSlot) t).rozbThreads$entity());
		}
		// зона тика — заранее, для главного потока (см. tickDue(int)); гонка безвредна, как у effRange
		if (tickRange[s] == TrackerReplay.RANGE_UNKNOWN) tickRange[s] = rangeOf(t);
		return s;
	}

	/**
	 * Нужен ли паре {@code updatePlayer}: у VMP он зовётся, если сдвинулся игрок или трекер; здесь — только если
	 * при этом видимость по формуле {@code updatePlayer} разошлась с {@code seenBy} (иначе вызов ничего не меняет).
	 */
	private boolean needUpdate(ChunkMap.TrackedEntity t, int s, ServerPlayer player, Vec3 pp, int view,
			ServerGamePacketListenerImpl conn, boolean moved) {
		if (!moved && !trackerMoved[s]) return false;
		Entity e = ((TrackerSlot) t).rozbThreads$entity();
		if (e == player) return false;
		boolean have = ((TrackerSlot) t).rozbThreads$seenBy().contains(conn);
		int r = effRange[s];
		if (r == 0) {
			// гонка безвредна: все потоки считают одно и то же значение, запись int атомарна
			r = ((IThreadedAnvilChunkStorageEntityTracker) t).invokeGetMaxTrackDistance();
			effRange[s] = r == 0 ? -1 : r;
		} else if (r < 0) {
			r = 0;
		}
		return visible(e, player, pp, Math.min(r, view)) != have;
	}

	/**
	 * Формула {@code TrackedEntity.updatePlayer} (26.2): расстояние по XZ ≤ min(дальность трекера, прорисовка × 16) и
	 * {@code broadcastToPlayer}; {@code isChunkTracked} у VMP всегда {@code true}. {@code range} — уже минимум.
	 *
	 * <p>Дальность здесь свежая ({@code getEffectiveRange}), а VMP внутри {@code updatePlayer} берёт свой кэш «на тик
	 * сервера» (первое значение за тик). Они расходятся, только если в этом же тике до фазы кто-то уже звал
	 * {@code updatePlayer} этого трекера, а потом у его сущности сменились пассажиры (дальность — максимум по пассажирам)
	 * или масштаб дальности сервера. До фазы трекера в тике мира {@code updatePlayer} зовут только выпуск нового трекера
	 * (спавн: пассажиры — жокеи — садятся до {@code addFreshEntity}, то есть кэш уже с ними) и чужие моды точечно
	 * (SkinRestorer — у трекеров игроков), а посадка и высадка идут в тике сущностей, пакетах и командах — после фазы
	 * или между тиками, когда кэш уже другого тика. Поэтому ложного нарушения в {@code strict} и пропуска нужного
	 * {@code updatePlayer} это не даёт; если всё же разойдётся — расхождение живёт один тик: со следующего тика кэш VMP
	 * пересчитывается и совпадает со свежим значением.
	 */
	private static boolean visible(Entity e, ServerPlayer player, Vec3 pp, int range) {
		Vec3 ep = e.position();
		double dx = pp.x - ep.x, dz = pp.z - ep.z;
		double d = range;
		return dx * dx + dz * dz <= d * d && e.broadcastToPlayer(player);
	}

	// ---------------------------------------------------------------- параллельный тик

	private void parallelTick(ChunkMap.DistanceManager dm) {
		TrackerPool pool = TrackerRuntime.pool();
		// рабочие просыпаются, пока главный выпускает staging и готовит шаг 0 (только при ожидании между шагами)
		pool.prewake();
		boolean full = TrackerRuntime.mode() == ThreadsConfig.TrackerMode.FULL
			&& ((TrackerDebugSyncAccess) level.debugSynchronizers()).rozbThreads$sleeping();
		// тик трекеров в пуле: только compute и только если сущности polymer узнаются (они остаются главному потоку)
		boolean poolTick = TrackerRuntime.poolTick() && !full && TrackerRuntime.mode() == ThreadsConfig.TrackerMode.COMPUTE
			&& TrackerRuntime.polymerOk();
		long timeout = TrackerRuntime.TIMEOUT_MS * 1_000_000L;
		long z0 = System.nanoTime(), par0 = parNanos;
		boolean step0ok = step0(dm, full, poolTick, pool, timeout);
		step0Nanos += System.nanoTime() - z0 - (parNanos - par0);
		if (!step0ok) {
			// позиции и карта VMP уже обновлены: доделать тик исходным путём VMP (staging, цикл по игрокам)
			abort = true;
			abandoned = true;
			Staging sg0 = st.positioned ? st : st.recounted();
			st = new Staging();
			sg0.sequential(null);
			sequentialLoop(dm, null, false);
			return;
		}
		markSeen = full || poolTick;
		lazyMainOnly = poolTick;
		TrackerRuntime.debug().phase(TrackerRuntime.stats().parallelTicks());
		// трекеры staging: секции — в обоих режимах, расхождения видимости — только в compute (в full их считает шаг 2)
		final Staging sg = st;
		final int np = playerCount;
		// игроки — тяжёлые первыми (вес — набор VMP игрока с прошлого тика): хвост шага короче; computePlayer пишет только
		// список своего игрока, отметки трекеров — одинаковые значения, так что порядок задач на итог не влияет
		for (int p = 0; p < np; p++) playerWeight[p] = sets[p].size();
		stepOrder.heavyFirst(playerWeight, np, playerOrder);
		final int[] ord = playerOrder;
		TrackerPool.StepResult r = runStep(pool, PoolSteps.Kind.STEP1, "s1 игроки", np + sg.stagedN, 1,
			i -> {
				if (i < np) {
					computePlayer(ord[i]);
				} else {
					sg.position(i - np);
					if (!full) sg.compute(i - np);
				}
			}, timeout);
		if (r.outcome() != TrackerPool.Outcome.DONE) {
			abort = true;
			abandoned = true;
			if (r.outcome() == TrackerPool.Outcome.TIMEOUT) {
				RozbThreads.LOG.error("Фаза трекера: рабочий поток не дошёл до барьера шага 1 за {} мс, стеки пула:\n{}",
					TrackerRuntime.TIMEOUT_MS, pool.stacks());
				TrackerRuntime.fail("таймаут барьера шага 1 (по игрокам)", null, null);
			} else {
				TrackerRuntime.fail("ошибка в шаге 1 (по игрокам)", r.error(), r.errorThread());
			}
			// шаг 1 ничего общего не менял: доделать тик исходным путём VMP с этого места (staging, цикл по игрокам)
			sg.recounted().sequential(null);
			st = new Staging();
			sequentialLoop(dm, null, false);
			return;
		}
		sg.positioned = true;
		if (full) {
			fullTick(pool, timeout);
		} else {
			if (poolTick) poolTickStep(pool, timeout);
			long y0 = System.nanoTime();
			computeReplay(poolTick);
			replayNanos += System.nanoTime() - y0;
			replayed = true;
		}
	}

	private TrackerPool.StepResult runStep(TrackerPool pool, PoolSteps.Kind kind, String name, int items, int chunk,
			TrackerPool.Task task, long timeout) {
		long t = System.nanoTime();
		TrackerPool.StepResult r = pool.run(name, items, chunk, task, timeout);
		parNanos += System.nanoTime() - t;
		waitNanos += r.waitNanos();
		mainWorkNanos += r.mainNanos();
		if (items > 0) {
			TrackerStats stats = TrackerRuntime.stats();
			stats.step(r.busyThreads());
			stats.poolSteps().record(kind, r.chunks(), items, r.mainChunks(), r.mainNanos(), r.waitNanos(), r.wakeNanos());
		}
		return r;
	}

	/** Режим {@code compute}: staging и списки игроков — на главном потоке в порядке VMP. */
	private void computeReplay(boolean poolTicked) {
		if (poolTicked) {
			replayPooled();
			return;
		}
		long s0 = System.nanoTime();
		int ticked = st.replay();
		stagingNanos += System.nanoTime() - s0;
		replay.plain(acts, playerCount, seen, epoch, order, replayOps);
		TrackerRuntime.stats().parallel(playerCount, replay.pairs, ticked + replay.ticked, replay.flips, replay.removes,
			st.stagedN);
	}

	/** Порядок проигрывания — в {@link TrackerReplay} (чистая Java, тесты); здесь — что он делает с трекерами и игроками. */
	private final TrackerReplay replay = new TrackerReplay();
	private final TrackerReplay.Ops replayOps = new TrackerReplay.Ops() {
		@Override
		public void playerPosition(int p) {
			((ServerPlayerEntityExtension) players[p]).vmpTracking$updatePosition();
		}

		@Override
		public void midway() {
			TrackerRuntime.debug().mainFault("проигрывание");
		}

		@Override
		public void remove(int p, Object tracker) {
			ChunkMap.TrackedEntity t = (ChunkMap.TrackedEntity) tracker;
			t.removePlayer(players[p]);
			sets[p].remove(t);
		}

		@Override
		public boolean quarantined(Object tracker) {
			return TrackerRuntime.quarantined((ChunkMap.TrackedEntity) tracker);
		}

		@Override
		public boolean quarantined(int s) {
			return TrackerRuntime.quarantined(slots[s]);
		}

		@Override
		public boolean tickDue(int s) {
			return TrackerPhase.this.tickDue(s);
		}

		@Override
		public void tryTick(int s) {
			((EntityTrackerExtension) slots[s]).tryTick();
		}

		@Override
		public void updatePlayer(int s, int p) {
			slots[s].updatePlayer(players[p]);
		}

		@Override
		public void add(int p, int s) {
			sets[p].add(slots[s]);
		}

		@Override
		public void updatePosition(int s) {
			((EntityTrackerExtension) slots[s]).updatePosition();
		}

		@Override
		public void flush(int s) {
			if (!sendBuf.empty(s)) sendBuf.flush(s, slots[s], TrackerPhase::sendBuffered);
		}
	};

	/**
	 * Зона тика трекера с номером {@code s}, посчитанная в шаге 1 ({@link #slotOf}); главный поток, после барьера.
	 *
	 * <p>Почему ответ шага 1 годится в момент первой встречи трекера на главном потоке. Секцию трекера зоны
	 * ({@code lastSectionPos}) меняют только его собственные {@code tryTick} и {@code updatePosition} — оба идут после
	 * этой проверки (у трекеров staging её меняет ещё {@code tickStaging}, но они в зону не входят, а выпуск из staging —
	 * в шаге 0). Уровни чанков ({@code SimulationChunkTracker.chunks}) меняет только главный поток в
	 * {@code runDistanceManagerUpdates} (начало тика мира и синхронная загрузка чанка); в шаге 1 главный поток ждёт
	 * барьер, рабочие чанков не просят, так что чтение карты из пула — чтение без писателя (так же её читает счёт мобов,
	 * {@code MobCountPass}). Разойтись с VMP ответ может в одном случае: чужой обработчик начала или конца отслеживания
	 * посреди проигрывания синхронно грузит чанк и этим двигает уровни — тогда трекер на краю зоны тика получит
	 * {@code sendChanges} по состоянию на начало фазы (на тик раньше или позже VMP).
	 */
	private boolean inTickingRange(int s) {
		byte r = tickRange[s];
		return r == TrackerReplay.RANGE_UNKNOWN ? inTickingRange(slots[s]) : r == TrackerReplay.RANGE_IN;
	}

	/**
	 * Тикать ли трекер с номером {@code s} при первой встрече (главный поток или рабочий, которому трекер принадлежит
	 * в шаге): чанк в зоне тика ({@link #inTickingRange(int)}) или, с {@link #farSync}, вне зоны с отставшей позицией
	 * (шаг 1) и зрителями сейчас — тогда {@code needsSync} ставится здесь, отметка — {@code RANGE_FAR_TICKED}. Зовётся
	 * один раз на трекер за тик.
	 *
	 * <p>Почему «отстала» из шага 1 годится здесь: отправленную позицию ({@code ServerEntity}) меняют только
	 * {@code sendChanges} и {@code updatePlayer} этого трекера, а оба идут после этого решения — как у VMP, где условие
	 * считается при первой встрече. Зрители же могут уйти раньше (снятие пары у другого игрока до первой встречи), их и
	 * проверяет поток тика.
	 */
	private boolean tickDue(int s) {
		byte r = tickRange[s];
		if (r == TrackerReplay.RANGE_UNKNOWN) r = rangeOf(slots[s]);
		if (r == TrackerReplay.RANGE_IN) return true;
		if (r != TrackerReplay.RANGE_FAR) return false;
		ChunkMap.TrackedEntity t = slots[s];
		if (!FarSyncCheck.viewed(t)) return false;
		FarSyncCheck.mark(t);
		tickRange[s] = TrackerReplay.RANGE_FAR_TICKED;
		return true;
	}

	/** Зона тика трекера и (с {@link #farSync}) отставание позиции — только чтение, для шага 1. */
	private byte rangeOf(ChunkMap.TrackedEntity t) {
		if (inTickingRange(t)) return TrackerReplay.RANGE_IN;
		return farSync && FarSyncCheck.stale(t) ? TrackerReplay.RANGE_FAR : TrackerReplay.RANGE_OUT;
	}

	private boolean inTickingRange(ChunkMap.TrackedEntity t) {
		SectionPos sp = ((IThreadedAnvilChunkStorageEntityTracker) t).getTrackedSection();
		return dm.inEntityTickingRange(ChunkPos.pack(sp.x(), sp.z()));
	}

	// ---------------------------------------------------------------- compute с тиком трекеров в пуле

	/**
	 * Шаг «тик трекеров» (пул, по трекерам зоны, которых шаг 1 встретил хоть у одного игрока): {@code tryTick}, если чанк
	 * в зоне тика сущностей, и {@code updatePosition}. Трекер и его {@code ServerEntity} принадлежат одному потоку;
	 * сущности в фазе трекера никто не меняет. Пакеты {@code sendChanges} не уходят, а ложатся в {@link #sendBuf} —
	 * главный отправит их при первой встрече трекера в порядке VMP ({@link #replayPooled}).
	 *
	 * <p>Почему порядок вызовов тот же, что у VMP. У трекера зоны VMP зовёт {@code tryTick} при первой встрече — до
	 * любого {@code updatePlayer} этого трекера в тике, то есть {@code sendChanges} идёт раньше {@code addPairing}; здесь
	 * так же: тик в пуле — до проигрывания. {@code updatePosition} VMP зовёт после цикла игроков, но между
	 * {@code tryTick} и ним прошлую позицию и секцию трекера никто не читает: зона тика посчитана шагом 1, «сдвинулся» —
	 * шагом 0, {@code updatePlayer} берёт позицию сущности. Рамки и сущности polymer ({@code mainOnly}) и трекеры staging
	 * остаются главному потоку.
	 */
	private void poolTickStep(TrackerPool pool, long timeout) {
		int n = 0;
		for (int s = 0; s < slotCount; s++) {
			if (seen[s] == epoch && !mainOnly[s]) tickList[n++] = s;
		}
		Staging sg = st;
		if (stagedTickList.length < sg.stagedN) stagedTickList = new int[Math.max(sg.stagedN, stagedTickList.length * 2)];
		int stN = 0;
		for (int i = 0; i < sg.stagedN; i++) {
			// без смены секции в первом цикле VMP до tryTick ничего не вызывается — тик в пуле с буфером сохраняет порядок
			if (!sg.stMainOnly[i] && !sg.stChanged[i]) stagedTickList[stN++] = i;
		}
		pooledN = n;
		pooledStagedN = stN;
		int total = n + stN;
		if (total == 0) return;
		sendBuf.ensure(slotCount + sg.stagedN);
		if (!poolTickLogged) {
			poolTickLogged = true;
			RozbThreads.LOG.info("Фаза трекера: тик трекеров зоны и staging идёт в пуле ({}), шаг 0 в пуле — {}; пакеты отправляет главный поток",
				TrackerRuntime.stats().trackerPool() ? "\"trackerPool\": true в конфиге" : "-D" + TrackerRuntime.POOL_TICK_PROPERTY + "=true",
				TrackerRuntime.poolStep0() ? "да" : "нет");
		}
		poolError.set(null);
		poolMain = Thread.currentThread();
		mainSendSlot = -1;
		mainSendOwner = null;
		int chunk = Math.max(1, total / (pool.size() * 8 + 8));
		final int zoneCount = n;
		TrackerPool.StepResult r;
		pooling = this;
		sendBuf.stepEpoch = epoch;
		try {
			r = runStep(pool, PoolSteps.Kind.TICK, "s2 тик трекеров", total, chunk, i -> {
				if (i < zoneCount) poolTickOne(tickList[i]);
				else poolTickStaged(sg, stagedTickList[i - zoneCount]);
			}, timeout);
		} finally {
			// с этого момента проснувшийся после таймаута рабочий свои рассылки выбрасывает (SendRoute.DROP)
			sendBuf.stepEpoch = 0;
			pooling = null;
		}
		if (r.outcome() == TrackerPool.Outcome.TIMEOUT) {
			RozbThreads.LOG.error("Фаза трекера: рабочий поток не дошёл до барьера (тик трекеров) за {} мс, стеки пула:\n{}",
				TrackerRuntime.TIMEOUT_MS, pool.stacks());
			// трекеры зависшего куска — в карантин; что с ними дальше, см. SendRoute
			for (int i : r.inFlight()) {
				ChunkMap.TrackedEntity t = i < zoneCount ? slots[tickList[i]] : sg.staged[stagedTickList[i - zoneCount]];
				TrackerRuntime.quarantine(t, r.settled(), i);
			}
			TrackerRuntime.fail("таймаут барьера: тик трекеров, в карантине трекеров " + r.inFlight().length, null, null);
			abandoned = true;
		} else if (r.outcome() != TrackerPool.Outcome.DONE) {
			// ошибка вне задачи (отладочный сбой пула): недоделанные трекеры дотикает главный поток при проигрывании
			TrackerRuntime.fail("ошибка в шаге «тик трекеров»", r.error(), r.errorThread());
			abandoned = true;
		}
		Throwable e = poolError.getAndSet(null);
		if (e != null) {
			// упавший tryTick не повторяется: часть пакетов уже в буфере, повтор отправил бы их дважды
			TrackerRuntime.fail("ошибка тика трекера в пуле", e, poolErrorThread);
			abandoned = true;
		}
	}

	/**
	 * Отказ на главном потоке посреди проигрывания: пакеты трекеров, до которых оно не дошло, всё равно надо отправить —
	 * их {@code sendChanges} уже сдвинул базу позиции, без этих пакетов клиент останется со старой до полной синхронизации.
	 */
	private void flushPooled() {
		int n = pooledN;
		pooledN = 0;
		for (int i = 0; i < n; i++) {
			int s = tickList[i];
			if (sendBuf.empty(s)) continue;
			ChunkMap.TrackedEntity t = slots[s];
			if (TrackerRuntime.quarantined(t)) sendBuf.drop(s);
			else sendBuf.flush(s, t, TrackerPhase::sendBuffered);
		}
		int stN = pooledStagedN;
		pooledStagedN = 0;
		int base = slotCount;
		for (int i = 0; i < stN; i++) {
			int si = stagedTickList[i];
			int s = base + si;
			if (sendBuf.empty(s)) continue;
			ChunkMap.TrackedEntity t = st.staged[si];
			if (TrackerRuntime.quarantined(t)) sendBuf.drop(s);
			else sendBuf.flush(s, t, TrackerPhase::sendBuffered);
		}
	}

	private void poolTickOne(int s) {
		Thread th = Thread.currentThread();
		TrackerPool.Worker w = th instanceof TrackerPool.Worker x ? x : null;
		ChunkMap.TrackedEntity owner = slots[s];
		if (POOL_SEND_DIRECT) {
			// опыт: буфер не включается
		} else if (w != null) {
			SendRoute.enter(w, sendBuf, epoch, s, owner);
		} else {
			mainSendSlot = s;
			mainSendOwner = owner;
		}
		try {
			EntityTrackerExtension t = (EntityTrackerExtension) owner;
			if (tickDue(s)) t.tryTick();
			t.updatePosition();
			pooled[s] = 1;
		} catch (Throwable e) {
			pooled[s] = 2;
			if (poolError.compareAndSet(null, e)) poolErrorThread = th.getName();
		} finally {
			if (w != null) SendRoute.leave(w);
			else {
				mainSendSlot = -1;
				mainSendOwner = null;
			}
		}
	}

	private void poolTickStaged(Staging sg, int si) {
		Thread th = Thread.currentThread();
		TrackerPool.Worker w = th instanceof TrackerPool.Worker x ? x : null;
		int s = slotCount + si;
		ChunkMap.TrackedEntity owner = sg.staged[si];
		if (POOL_SEND_DIRECT) {
			// опыт: буфер не включается
		} else if (w != null) {
			SendRoute.enter(w, sendBuf, epoch, s, owner);
		} else {
			mainSendSlot = s;
			mainSendOwner = owner;
		}
		try {
			if (sg.tickDue(si)) {
				((EntityTrackerExtension) owner).tryTick();
				sg.stTicked[si] = true;
			} else {
				sg.stTicked[si] = false;
			}
			sg.stPooled[si] = 1;
		} catch (Throwable e) {
			sg.stPooled[si] = 2;
			if (poolError.compareAndSet(null, e)) poolErrorThread = th.getName();
		} finally {
			if (w != null) SendRoute.leave(w);
			else {
				mainSendSlot = -1;
				mainSendOwner = null;
			}
		}
	}

	private static volatile boolean dropLogged;

	/**
	 * Из миксина рассылки трекера: true — вызов отменить (пакет в буфере или выброшен), false — обычная рассылка.
	 * Рабочий пула решает по своим полям ({@link SendRoute}): после таймаута шага он не шлёт напрямую, а выбрасывает.
	 * Главный поток берёт задачи шага только внутри {@code runStep} и зависнуть «после шага» не может — ему хватает поля
	 * {@link #pooling}.
	 */
	private static boolean buffer(Object tracker, Object kind, Object packet) {
		Thread th = Thread.currentThread();
		if (th instanceof TrackerPool.Worker w) {
			int r = SendRoute.fromWorker(w, tracker, kind, packet);
			if (r == SendRoute.DROP && !dropLogged) {
				dropLogged = true;
				RozbThreads.LOG.warn("Фаза трекера: поток {} доделывает тик трекера после таймаута шага — его рассылки "
					+ "выброшены (трекер в карантине; клиенты его зрителей получат состояние с ближайшей синхронизацией)",
					th.getName());
			}
			return r != SendRoute.DIRECT;
		}
		TrackerPhase ph = pooling;
		if (ph == null || th != ph.poolMain) return false;
		int s = ph.mainSendSlot;
		if (s < 0) return false;
		ph.sendBuf.add(s, ph.mainSendOwner, tracker, kind, packet);
		return true;
	}

	public static boolean bufferTracking(Object tracker, Object packet) {
		return buffer(tracker, SendBuffer.TRACKING, packet);
	}

	public static boolean bufferSelf(Object tracker, Object packet) {
		return buffer(tracker, SendBuffer.SELF, packet);
	}

	public static boolean bufferFiltered(Object tracker, Object packet, Predicate<ServerPlayer> filter) {
		return buffer(tracker, filter, packet);
	}

	@SuppressWarnings("unchecked")
	private static void sendBuffered(Object tracker, Object kind, Object packet) {
		ChunkMap.TrackedEntity t = (ChunkMap.TrackedEntity) tracker;
		Packet<? super ClientGamePacketListener> p = (Packet<? super ClientGamePacketListener>) packet;
		if (kind == SendBuffer.TRACKING) t.sendToTrackingPlayers(p);
		else if (kind == SendBuffer.SELF) t.sendToTrackingPlayersAndSelf(p);
		else t.sendToTrackingPlayersFiltered(p, (Predicate<ServerPlayer>) kind);
	}

	/**
	 * Проигрывание после тика в пуле: то же, что {@link #computeReplay}, но при первой встрече трекера главный поток не
	 * тикает его, а отправляет его буфер; {@code updatePosition} остаётся только тем, кого пул не доделал. Трекеры в
	 * карантине (зависший рабочий) не трогаются вовсе.
	 */
	private void replayPooled() {
		boolean anyQ = TrackerRuntime.anyQuarantined();
		long s0 = System.nanoTime();
		int ticked = st.replayPooled(anyQ);
		stagingNanos += System.nanoTime() - s0;
		replay.pooled(acts, playerCount, met, epoch, order, pooled, tickRange, anyQ, replayOps);
		// буферы, до которых проигрывание не дошло (карантин), следующему тику остаться не должны: номера раздаются заново
		for (int i = 0; i < pooledN; i++) sendBuf.drop(tickList[i]);
		pooledN = 0;
		int base = slotCount;
		for (int i = 0; i < pooledStagedN; i++) sendBuf.drop(base + stagedTickList[i]);
		pooledStagedN = 0;
		TrackerRuntime.stats().parallel(playerCount, replay.pairs, ticked + replay.ticked, replay.flips, replay.removes,
			st.stagedN);
	}

	// ---------------------------------------------------------------- режим full

	private void fullTick(TrackerPool pool, long timeout) {
		int n = 0, pairs = 0, tickN = 0, flips = 0, removes = 0;
		int[] mainTick = new int[0];
		int mainTickN = 0;
		pairCount = 0;
		List<Object> stale = null;
		// слияние (главный): наборы игроков и позиции VMP игроков, пары по трекерам — только по действиям, которые что-то
		// меняют (их немного); трекеры к тику — по отметкам шага 1, без обхода всех пар
		for (int p = 0; p < playerCount; p++) {
			ServerPlayer player = players[p];
			ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> set = sets[p];
			PlayerActions a = acts[p];
			((ServerPlayerEntityExtension) player).vmpTracking$updatePosition();
			if (p == playerCount / 2) TrackerRuntime.debug().mainFault("слияние");
			pairs += a.size() - a.removes();
			for (int c = 0, cn = a.changeCount(); c < cn; c++) {
				int act = a.act(a.changeAt(c));
				if (PlayerActions.isRemove(act)) {
					ChunkMap.TrackedEntity t = (ChunkMap.TrackedEntity) a.removed(act);
					set.remove(t);
					removes++;
					int s = ((TrackerSlot) t).rozbThreads$slot(epoch);
					if (s < 0) {
						// трекер уже снят из VMP (removeEntityTracker) — в шаги не попадает, пару снимет главный
						if (stale == null) stale = new ArrayList<>();
						stale.add(t);
						stale.add(player);
					} else {
						addPair(s, p, (byte) 0);
					}
					continue;
				}
				int s = PlayerActions.slot(act);
				if (PlayerActions.isFlip(act)) {
					addPair(s, p, (byte) 1);
					flips++;
				}
				if (PlayerActions.isNew(act)) set.add(slots[s]);
			}
		}
		for (int s = 0; s < slotCount; s++) {
			if (seen[s] != epoch) continue;
			order[n++] = s;
			// решение и needsSync — на главном до шага 2; тикает рабочий после барьера раздачи
			if (!tickDue(s)) continue;
			if (mainOnly[s]) {
				if (mainTickN == mainTick.length) mainTick = Arrays.copyOf(mainTick, Math.max(8, mainTickN * 2));
				mainTick[mainTickN++] = s;
			} else {
				tickList[tickN++] = s;
			}
		}
		int buckets = bucketPairs();
		// трекеры staging, которые идут в пул (остальные — на главном после шага 2)
		Staging sg = st;
		int[] stWork = new int[sg.stagedN];
		int stN = 0;
		for (int i = 0; i < sg.stagedN; i++) if (!sg.stMainOnly[i]) stWork[stN++] = i;
		final int stagedWork = stN;
		boolean broken = false;

		// шаг 2: staging целиком и tryTick трекеров зоны
		int items2 = stagedWork + tickN;
		int chunk2 = Math.max(1, items2 / (pool.size() * 8 + 8));
		SlotOf of2 = i -> i < stagedWork ? sg.staged[stWork[i]] : slots[tickList[i - stagedWork]];
		TrackerPool.Task task2 = i -> {
			if (i < stagedWork) sg.task(stWork[i]);
			else ((EntityTrackerExtension) slots[tickList[i - stagedWork]]).tryTick();
		};
		TrackerPool.StepResult r2 = runStep(pool, PoolSteps.Kind.TICK, "s2 тик трекеров", items2, chunk2, task2, timeout);
		if (r2.outcome() != TrackerPool.Outcome.DONE) {
			broken = true;
			recover("шаг 2 (staging и тик трекеров)", pool, r2, of2, task2);
		}
		for (int i = 0; i < sg.stagedN; i++) if (sg.stMainOnly[i]) sg.task(i);
		for (int k = 0; k < mainTickN; k++) ((EntityTrackerExtension) slots[mainTick[k]]).tryTick();

		// шаг 3: пары по трекерам
		if (!broken) {
			int chunk3 = Math.max(1, buckets / (pool.size() * 8 + 8));
			TrackerPool.Task task3 = i -> applyBucket(bucketSlots[i]);
			TrackerPool.StepResult r3 = runStep(pool, PoolSteps.Kind.PAIRS, "s3 пары", buckets, chunk3, task3, timeout);
			if (r3.outcome() != TrackerPool.Outcome.DONE) {
				broken = true;
				recover("шаг 3 (пары по трекерам)", pool, r3, i -> slots[bucketSlots[i]], task3);
			}
		} else {
			for (int i = 0; i < buckets; i++) {
				if (!TrackerRuntime.quarantined(slots[bucketSlots[i]])) applyBucket(bucketSlots[i]);
			}
		}
		// пары трекеров «только на главном»
		for (int s = 0; s < slotCount; s++) {
			if (mainOnly[s] && bucketStart[s + 1] > bucketStart[s]) applyBucket(s);
		}
		if (stale != null) {
			for (int i = 0; i < stale.size(); i += 2) {
				((ChunkMap.TrackedEntity) stale.get(i)).removePlayer((ServerPlayer) stale.get(i + 1));
			}
		}
		// шаг 4: позиции VMP трекеров
		for (int k = 0; k < n; k++) {
			ChunkMap.TrackedEntity t = slots[order[k]];
			if (!broken || !TrackerRuntime.quarantined(t)) ((EntityTrackerExtension) t).updatePosition();
		}
		if (broken) {
			abandoned = true;
			st = new Staging();
		}
		TrackerRuntime.stats().parallel(playerCount, pairs, tickN + mainTickN, flips, removes, sg.stagedN);
	}

	private void addPair(int s, int p, byte kind) {
		if (pairCount == pairSlot.length) {
			int c = pairCount * 2;
			pairSlot = Arrays.copyOf(pairSlot, c);
			pairPlayer = Arrays.copyOf(pairPlayer, c);
			pairKind = Arrays.copyOf(pairKind, c);
			sortedPlayer = Arrays.copyOf(sortedPlayer, c);
			sortedKind = Arrays.copyOf(sortedKind, c);
		}
		pairSlot[pairCount] = s;
		pairPlayer[pairCount] = p;
		pairKind[pairCount] = kind;
		pairCount++;
	}

	/** Пары — по трекерам (сортировка подсчётом, порядок игроков внутри трекера сохраняется); список трекеров для шага 3. */
	private int bucketPairs() {
		Arrays.fill(bucketStart, 0, slotCount + 1, 0);
		for (int i = 0; i < pairCount; i++) bucketStart[pairSlot[i] + 1]++;
		for (int s = 0; s < slotCount; s++) bucketStart[s + 1] += bucketStart[s];
		int[] fill = Arrays.copyOf(bucketStart, slotCount);
		for (int i = 0; i < pairCount; i++) {
			int pos = fill[pairSlot[i]]++;
			sortedPlayer[pos] = pairPlayer[i];
			sortedKind[pos] = pairKind[i];
		}
		int b = 0;
		for (int s = 0; s < slotCount; s++) {
			if (bucketStart[s + 1] > bucketStart[s] && !mainOnly[s]) bucketSlots[b++] = s;
		}
		return b;
	}

	private void applyBucket(int s) {
		ChunkMap.TrackedEntity t = slots[s];
		for (int j = bucketStart[s], end = bucketStart[s + 1]; j < end; j++) {
			ServerPlayer player = players[sortedPlayer[j]];
			if (sortedKind[j] == 0) t.removePlayer(player);
			else t.updatePlayer(player);
		}
	}

	@FunctionalInterface
	private interface SlotOf {
		ChunkMap.TrackedEntity tracker(int index);
	}

	/**
	 * Шаг 2 или 3 не дошёл до барьера (ошибка или таймаут): то, что рабочий взял и не отпустил, — в карантин (данные
	 * трекера заняты), невыполненное — на главном потоке; упавшая задача повторяется один раз, вторая ошибка — в лог,
	 * задача пропускается.
	 */
	private void recover(String what, TrackerPool pool, TrackerPool.StepResult r, SlotOf trackerOf, TrackerPool.Task task) {
		if (r.outcome() == TrackerPool.Outcome.TIMEOUT) {
			RozbThreads.LOG.error("Фаза трекера: рабочий поток не дошёл до барьера ({}) за {} мс, стеки пула:\n{}", what,
				TrackerRuntime.TIMEOUT_MS, pool.stacks());
			for (int i : r.inFlight()) TrackerRuntime.quarantine(trackerOf.tracker(i), r.settled(), i);
			TrackerRuntime.fail("таймаут барьера: " + what + ", в карантине трекеров " + r.inFlight().length, null, null);
		} else {
			TrackerRuntime.fail("ошибка: " + what, r.error(), r.errorThread());
		}
		for (int i : r.leftover()) {
			if (TrackerRuntime.quarantined(trackerOf.tracker(i))) continue;
			try {
				task.run(i);
			} catch (Throwable e) {
				RozbThreads.LOG.error("Фаза трекера: повтор задачи на главном потоке тоже упал ({}), трекер пропущен в этом "
					+ "тике", what, e);
			}
		}
	}

	// ---------------------------------------------------------------- исходный путь (порт VMP) для отказа и карантина

	/**
	 * Порт {@code NearbyEntityTracking.tick0} VMP целиком; {@code skip} — трекеры в карантине: их не тикают, не меняют
	 * им зрителей и не трогают в наборах игроков (в {@code areaMap} они при этом остаются как есть).
	 */
	private void sequentialTick(ChunkMap.DistanceManager dm, Predicate<ChunkMap.TrackedEntity> skip) {
		this.dm = dm;
		acc.rozbThreads$ticketManager(dm);
		st.release(false);
		st.positionAll();
		st.sequential(skip);
		AreaMap<ChunkMap.TrackedEntity> area = acc.rozbThreads$areaMap();
		for (var it = acc.rozbThreads$tracker2ChunkPos().reference2LongEntrySet().iterator(); it.hasNext(); ) {
			Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
			ChunkPos pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(((TrackerSlot) e.getKey()).rozbThreads$entity());
			if (pos.pack() != e.getLongValue()) {
				area.update(e.getKey(), pos.x(), pos.z(), acc.rozbThreads$getChunkViewDistance(e.getKey()));
				e.setValue(pos.pack());
			}
		}
		sequentialLoop(dm, skip, false);
	}

	/** Цикл по игрокам из {@code tick0} VMP (после шага 0), дословно; без массивов фазы. */
	private void sequentialLoop(ChunkMap.DistanceManager dm, Predicate<ChunkMap.TrackedEntity> skip, boolean allMoved) {
		AreaMap<ChunkMap.TrackedEntity> area = acc.rozbThreads$areaMap();
		ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> tickList = new ReferenceLinkedOpenHashSet<>();
		for (var entry : acc.rozbThreads$playerTrackers().reference2ReferenceEntrySet()) {
			ServerPlayer player = entry.getKey();
			Set<ChunkMap.TrackedEntity> current = area.getObjectsInRange(TrackerNearbyAccess.rozbThreads$getEntityChunkPos(player).pack());
			boolean moved = ((ServerPlayerEntityExtension) player).vmpTracking$isPositionUpdated() || allMoved;
			((ServerPlayerEntityExtension) player).vmpTracking$updatePosition();
			ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> trackers = entry.getValue();
			for (ObjectListIterator<ChunkMap.TrackedEntity> it = trackers.iterator(); it.hasNext(); ) {
				ChunkMap.TrackedEntity t = it.next();
				if (skip != null && skip.test(t)) continue;
				if (current.contains(t)) {
					handle(dm, player, moved, t, tickList, farSync);
				} else {
					t.removePlayer(player);
					it.remove();
				}
			}
			for (ChunkMap.TrackedEntity t : current) {
				if (skip != null && skip.test(t)) continue;
				if (!trackers.contains(t)) {
					handle(dm, player, moved, t, tickList, farSync);
					trackers.add(t);
				}
			}
		}
		for (ChunkMap.TrackedEntity t : tickList) ((EntityTrackerExtension) t).updatePosition();
	}

	private static void handle(ChunkMap.DistanceManager dm, ServerPlayer player, boolean moved, ChunkMap.TrackedEntity t,
			ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> tickList, boolean farSync) {
		SectionPos sp = ((IThreadedAnvilChunkStorageEntityTracker) t).getTrackedSection();
		if (tickList.add(t) && (dm.inEntityTickingRange(ChunkPos.pack(sp.x(), sp.z()))
				|| farSync && FarSyncCheck.markIfDue(t))) {
			((EntityTrackerExtension) t).tryTick();
		}
		if (moved || ((EntityTrackerExtension) t).isPositionUpdated()) t.updatePlayer(player);
	}

	ServerLevel level() {
		return level;
	}

	/** Проверка по команде: без сведений «кто сдвинулся» (все пары проверяются по формуле). */
	TrackerCheck.Result checkNow() {
		check.forget();
		return check.run();
	}
}
