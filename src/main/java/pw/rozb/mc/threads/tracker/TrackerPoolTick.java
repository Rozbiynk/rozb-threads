package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsLog;
import pw.rozb.mc.threads.ThreadsProps;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Режим {@code compute} с тиком трекеров в пуле (шаг 2): буфер рассылки пакетов, запуск шага тика, отправка буфера в
 * порядке VMP ({@link #replayPooled}) и доотправка при отказе ({@link #flushPooled}).
 */
final class TrackerPoolTick {
	private static final int POOL_TICK_MIN = 256;
	/** Опыт для стенда с ботами: пакеты тика в пуле уходят прямо из рабочего потока, без буфера (порядок с парами не соблюдён). */
	private static final boolean POOL_SEND_DIRECT = ThreadsProps.flag(ThreadsProps.TRACKER_POOL_SEND_DIRECT);
	/**
	 * Фаза, у которой сейчас идёт шаг «тик трекеров» (миры тикают по очереди), — для главного потока как участника шага;
	 * рабочие пула решают по своим полям ({@link SendRoute}). null — рассылка главного идёт как обычно.
	 */
	private static volatile TrackerPoolTick pooling;
	private static boolean poolTickLogged;
	private static volatile boolean dropLogged;

	final SendBuffer sendBuf = new SendBuffer();
	/** Главный поток как участник шага (пул зовёт задачи и на нём): номер трекера, чей тик идёт; -1 — никакой. */
	private Thread poolMain;
	private int mainSendSlot = -1;
	private Object mainSendOwner;
	private int[] tickList = new int[256];
	private int pooledN;
	private int[] stagedTickList = new int[64];
	private int pooledStagedN;
	private final AtomicReference<Throwable> poolError = new AtomicReference<>();
	private volatile String poolErrorThread;

	void ensure(int c) {
		sendBuf.ensure(c);
		tickList = Arrays.copyOf(tickList, c);
	}

	boolean hasPending() {
		return pooledN > 0 || pooledStagedN > 0;
	}

	void flushSlot(int slot, ChunkMap.TrackedEntity tracker) {
		if (!sendBuf.empty(slot)) sendBuf.flush(slot, tracker, TrackerPoolTick::sendBuffered);
	}

	/**
	 * Шаг «тик трекеров» (пул, по трекерам зоны, которых шаг 1 встретил хоть у одного игрока): {@code tryTick}, если чанк
	 * в зоне тика сущностей, и {@code updatePosition}. Трекер и его {@code ServerEntity} принадлежат одному потоку;
	 * сущности в фазе трекера никто не меняет. Пакеты {@code sendChanges} не уходят, а ложатся в {@link #sendBuf} —
	 * главный отправит их при первой встрече трекера в порядке VMP ({@link #replayPooled}).
	 *
	 * <p>Возвращает {@code true}, если фазу нужно пометить как {@code abandoned} (таймаут или ошибка шага/тика).
	 */
	boolean runStep(ServerLevel level, TrackerSlots slots, TrackerStaging sg, TrackerVisibility vis, int epoch,
			boolean farSync, TrackerPool pool, long timeout, TrackerSlots.StepRunner runner) {
		int n = 0;
		if (slots.sparse) {
			for (int c = 0; c < slots.occupied.chunks(); c++) {
				for (int k = 0; k < slots.occupied.count(c); k++) {
					int slot = slots.occupied.at(c, k);
					if (slots.seen[slot] == epoch && !slots.mainOnly[slot]) tickList[n++] = slot;
				}
			}
		} else {
			for (int slot = 0; slot < slots.slotCount; slot++) {
				if (slots.seen[slot] == epoch && !slots.mainOnly[slot]) tickList[n++] = slot;
			}
		}
		if (stagedTickList.length < sg.stagedN) stagedTickList = new int[Math.max(sg.stagedN, stagedTickList.length * 2)];
		int stN = 0;
		for (int i = 0; i < sg.stagedN; i++) {
			// без смены секции в первом цикле VMP до tryTick ничего не вызывается — тик в пуле с буфером сохраняет порядок
			if (!sg.stMainOnly[i] && !sg.stChanged[i]) stagedTickList[stN++] = i;
		}
		pooledN = n;
		pooledStagedN = stN;
		int total = n + stN;
		if (!TrackerDispatchGate.shouldPoolTick(total, POOL_TICK_MIN, TrackerRuntime.MIN_PAIRS, TrackerRuntime.debug().any())) {
			// replayPooled() сам напрямую оттикает все трекеры с pooled[s] == 0 / stPooled[i] == 0 без SendBuffer
			pooledN = 0;
			pooledStagedN = 0;
			return false;
		}
		sendBuf.ensure(slots.slotCount + sg.stagedN);
		if (!poolTickLogged) {
			poolTickLogged = true;
			ThreadsLog.detail(RozbThreads.LOG, "Фаза трекера: тик трекеров зоны и staging идёт в пуле ({}), шаг 0 в пуле — {}; пакеты отправляет главный поток",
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
			r = runner.run(PoolSteps.Kind.TICK, "s2 тик трекеров", total, chunk, i -> {
				if (i < zoneCount) poolTickOne(slots, vis, epoch, tickList[i]);
				else poolTickStaged(slots, sg, epoch, farSync, stagedTickList[i - zoneCount]);
			}, timeout);
		} finally {
			// с этого момента проснувшийся после таймаута рабочий свои рассылки выбрасывает (SendRoute.DROP)
			sendBuf.stepEpoch = 0;
			pooling = null;
		}
		boolean abandoned = false;
		if (r.outcome() == TrackerPool.Outcome.TIMEOUT) {
			RozbThreads.LOG.error("Фаза трекера: рабочий поток не дошёл до барьера (тик трекеров) за {} мс, стеки пула:\n{}",
				TrackerRuntime.TIMEOUT_MS, pool.stacks());
			// трекеры зависшего куска — в карантин; что с ними дальше, см. SendRoute
			for (int i : r.inFlight()) {
				ChunkMap.TrackedEntity t = i < zoneCount ? slots.slots[tickList[i]] : sg.staged[stagedTickList[i - zoneCount]];
				TrackerRuntime.quarantine(t, level, r.settled(), i);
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
		return abandoned;
	}

	/**
	 * Отказ на главном потоке посреди проигрывания: пакеты трекеров, до которых оно не дошло, всё равно надо отправить —
	 * их {@code sendChanges} уже сдвинул базу позиции, без этих пакетов клиент останется со старой до полной синхронизации.
	 */
	void flushPooled(TrackerSlots slots, TrackerStaging sg) {
		int n = pooledN;
		pooledN = 0;
		for (int i = 0; i < n; i++) {
			int slot = tickList[i];
			if (sendBuf.empty(slot)) continue;
			ChunkMap.TrackedEntity t = slots.slots[slot];
			if (TrackerRuntime.quarantined(t)) sendBuf.drop(slot);
			else sendBuf.flush(slot, t, TrackerPoolTick::sendBuffered);
		}
		int stN = pooledStagedN;
		pooledStagedN = 0;
		int base = slots.slotCount;
		for (int i = 0; i < stN; i++) {
			int si = stagedTickList[i];
			int slot = base + si;
			if (sendBuf.empty(slot)) continue;
			ChunkMap.TrackedEntity t = sg.staged[si];
			if (TrackerRuntime.quarantined(t)) sendBuf.drop(slot);
			else sendBuf.flush(slot, t, TrackerPoolTick::sendBuffered);
		}
	}

	private void poolTickOne(TrackerSlots slots, TrackerVisibility vis, int epoch, int slot) {
		Thread th = Thread.currentThread();
		TrackerPool.Worker w = th instanceof TrackerPool.Worker x ? x : null;
		ChunkMap.TrackedEntity owner = slots.slots[slot];
		if (POOL_SEND_DIRECT) {
			// опыт: буфер не включается
		} else if (w != null) {
			SendRoute.enter(w, sendBuf, epoch, slot, owner);
		} else {
			mainSendSlot = slot;
			mainSendOwner = owner;
		}
		try {
			EntityTrackerExtension t = (EntityTrackerExtension) owner;
			if (vis.tickDue(slot)) t.tryTick();
			t.updatePosition();
			slots.pooled[slot] = 1;
		} catch (Throwable e) {
			slots.pooled[slot] = 2;
			if (poolError.compareAndSet(null, e)) poolErrorThread = th.getName();
		} finally {
			if (w != null) SendRoute.leave(w);
			else {
				mainSendSlot = -1;
				mainSendOwner = null;
			}
		}
	}

	private void poolTickStaged(TrackerSlots slots, TrackerStaging sg, int epoch, boolean farSync, int si) {
		Thread th = Thread.currentThread();
		TrackerPool.Worker w = th instanceof TrackerPool.Worker x ? x : null;
		int slot = slots.slotCount + si;
		ChunkMap.TrackedEntity owner = sg.staged[si];
		if (POOL_SEND_DIRECT) {
			// опыт: буфер не включается
		} else if (w != null) {
			SendRoute.enter(w, sendBuf, epoch, slot, owner);
		} else {
			mainSendSlot = slot;
			mainSendOwner = owner;
		}
		try {
			if (sg.tickDue(si, farSync)) {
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

	/**
	 * Проигрывание после тика в пуле: то же, что {@code computeReplay}, но при первой встрече трекера главный поток не
	 * тикает его, а отправляет его буфер; {@code updatePosition} остаётся только тем, кого пул не доделал. Трекеры в
	 * карантине (зависший рабочий) не трогаются вовсе.
	 */
	void replayPooled(TrackerSlots slots, TrackerStaging sg, TrackerReplay replay, TrackerReplay.Ops replayOps,
			TrackerTimings times, int epoch, boolean farSync) {
		boolean anyQ = TrackerRuntime.anyQuarantined();
		long s0 = System.nanoTime();
		int ticked = sg.replayPooled(anyQ, farSync, slots.slotCount, sendBuf, TrackerPoolTick::sendBuffered);
		times.stagingNanos += System.nanoTime() - s0;
		replay.pooled(slots.acts, slots.playerCount, slots.met, epoch, slots.order, slots.pooled, slots.tickRange, anyQ, replayOps);
		// буферы, до которых проигрывание не дошло (карантин), следующему тику остаться не должны: номера раздаются заново
		for (int i = 0; i < pooledN; i++) sendBuf.drop(tickList[i]);
		pooledN = 0;
		int base = slots.slotCount;
		for (int i = 0; i < pooledStagedN; i++) sendBuf.drop(base + stagedTickList[i]);
		pooledStagedN = 0;
		TrackerRuntime.stats().parallel(slots.playerCount, replay.pairs, ticked + replay.ticked, replay.flips, replay.removes,
			sg.stagedN);
	}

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
		TrackerPoolTick pt = pooling;
		if (pt == null || th != pt.poolMain) return false;
		int slot = pt.mainSendSlot;
		if (slot < 0) return false;
		pt.sendBuf.add(slot, pt.mainSendOwner, tracker, kind, packet);
		return true;
	}

	static boolean bufferTracking(Object tracker, Object packet) {
		return buffer(tracker, SendBuffer.TRACKING, packet);
	}

	static boolean bufferSelf(Object tracker, Object packet) {
		return buffer(tracker, SendBuffer.SELF, packet);
	}

	static boolean bufferFiltered(Object tracker, Object packet, Predicate<ServerPlayer> filter) {
		return buffer(tracker, filter, packet);
	}

	@SuppressWarnings("unchecked")
	static void sendBuffered(Object tracker, Object kind, Object packet) {
		ChunkMap.TrackedEntity t = (ChunkMap.TrackedEntity) tracker;
		Packet<? super ClientGamePacketListener> p = (Packet<? super ClientGamePacketListener>) packet;
		if (kind == SendBuffer.TRACKING) t.sendToTrackingPlayers(p);
		else if (kind == SendBuffer.SELF) t.sendToTrackingPlayersAndSelf(p);
		else t.sendToTrackingPlayersFiltered(p, (Predicate<ServerPlayer>) kind);
	}
}
