package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.maps.AreaMap;
import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsProps;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;

import java.util.Arrays;
import java.util.Iterator;

/**
 * Буферы трекеров и игроков {@link TrackerPhase} и шаг 0 (выделение номеров, сбор позиций в пуле или на главном
 * потоке, обновление {@code AreaMap}).
 */
final class TrackerSlots {
	/**
	 * Меньше трекеров — обход шага 0 идёт на главном потоке: будить пул дороже. Свойство JVM стенда — чтобы сценарий с
	 * парой сотен сущностей (эталон {@code tracker-same.py}) шёл путём с пулом.
	 */
	static final int STEP0_PARALLEL_FROM = Math.max(0, ThreadsProps.intVal(ThreadsProps.TRACKER_STEP0_FROM, 2048));
	private static final int STEP0_CHUNK = 256;
	private static boolean rawLogged;

	@FunctionalInterface
	interface StepRunner {
		TrackerPool.StepResult run(PoolSteps.Kind kind, String name, int items, int chunk, TrackerPool.Task task, long timeout);
	}

	// массивы фазы; после ошибки или таймаута рабочий мог остаться с ними — тогда фаза их больше не трогает
	ChunkMap.TrackedEntity[] slots = new ChunkMap.TrackedEntity[256];
	boolean[] trackerMoved = new boolean[256];
	boolean[] mainOnly = new boolean[256];
	int[] effRange = new int[256];
	/**
	 * Чанк трекера в зоне тика сущностей ({@code handleTracker} VMP) — {@code TrackerReplay.RANGE_*}: 0 — ещё не
	 * считано, 1 — да, 2 — нет, 3 — нет, а позиция у клиентов отстала (только с {@code farSync}). Считают рабочие шага
	 * 1 при первой встрече трекера, читает главный поток после барьера; 4 («вне зоны, дотикан») пишет поток, тикавший
	 * трекер.
	 */
	byte[] tickRange = new byte[256];
	int[] seen = new int[256];
	int[] order = new int[256];
	/** Первая встреча трекера главным потоком при проигрывании (в этом режиме {@link #seen} уже отметил шаг 1). */
	int[] met = new int[256];
	/** Итог тика трекера в пуле: 0 — не тикал (тикает главный), 1 — сделан целиком, 2 — упал посреди (пакеты в буфере). */
	byte[] pooled = new byte[256];
	/** Шаг 0 в пуле: чанк трекера из карты VMP и чанк по текущей позиции сущности. */
	private long[] oldPos = new long[256], newPos = new long[256];
	int slotCount;

	ServerPlayer[] players = new ServerPlayer[16];
	@SuppressWarnings("unchecked")
	ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity>[] sets = new ReferenceLinkedOpenHashSet[16];
	PlayerActions[] acts = new PlayerActions[0];
	/** Шаг 1: вес игрока (размер набора VMP) и порядок раздачи — тяжёлые первыми ({@link StepOrder}). */
	private int[] playerWeight = new int[16];
	int[] playerOrder = new int[16];
	private final StepOrder stepOrder = new StepOrder();
	int playerCount;

	/** Шаг 0 в пуле: трекеры, сменившие чанк (отмечают рабочие, читает главный после барьера). */
	private final ChunkMarks step0Moved = new ChunkMarks();
	final ChunkMarks occupied = new ChunkMarks();
	boolean sparse;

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
	boolean runStep0(TrackerNearbyAccess acc, AreaMap<ChunkMap.TrackedEntity> areaMap, int epoch, TrackerPool pool,
			long timeout, TrackerTimings times, TrackerPoolTick poolTick, StepRunner runner) {
		Reference2LongOpenHashMap<ChunkMap.TrackedEntity> t2c = acc.rozbThreads$tracker2ChunkPos();
		int n = 0;
		sparse = false;
		boolean ok = true;
		if (TrackerRuntime.poolStep0() && t2c.size() >= STEP0_PARALLEL_FROM) {
			// чтение позиции каждой сущности (промахи кэша на тысячах объектов) — по потокам пула: оно ничего общего не
			// меняет, каждый номер пишет один поток; карту VMP и AreaMap после барьера меняет главный, только у сменивших чанк
			times.step0Pooled = true;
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
				ensureSlots(n, poolTick);
			} else {
				if (!rawLogged) {
					rawLogged = true;
					RozbThreads.LOG.warn("Фаза трекера: таблица tracker2ChunkPos не читается напрямую ({}) — записи шага 0 "
						+ "собирает главный поток", RawTable.problem().isEmpty() ? t2c.getClass().getName() : RawTable.problem());
				}
				keys = null;
				vals = null;
				ensureSlots(t2c.size(), poolTick);
				for (Iterator<Reference2LongMap.Entry<ChunkMap.TrackedEntity>> it = t2c.reference2LongEntrySet().iterator(); it.hasNext(); ) {
					Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
					slots[n] = e.getKey();
					oldPos[n] = e.getLongValue();
					n++;
				}
			}
			final ChunkMarks moved = step0Moved;
			moved.reset(n, STEP0_CHUNK);
			// После пика таблица может остаться большой. Номера ячеек сохраняем для replay.
			sparse = raw && t2c.size() <= n / 4;
			if (sparse) occupied.reset(n, STEP0_CHUNK);
			times.collectNanos += System.nanoTime() - c0;
			TrackerPool.StepResult r = runner.run(PoolSteps.Kind.STEP0, "s0 позиции", n, STEP0_CHUNK, i -> {
				ChunkMap.TrackedEntity t;
				long was;
				if (raw) {
					t = (ChunkMap.TrackedEntity) keys[i];
					slots[i] = t;
					if (t == null) return;
					if (sparse) occupied.mark(i);
					was = vals[i];
				} else {
					t = slots[i];
					was = oldPos[i];
				}
				long now = step0One(t, i, epoch);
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
				updateMapAll(acc, areaMap, t2c);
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
				times.mapNanos += System.nanoTime() - m0;
			}
		} else {
			ensureSlots(t2c.size(), poolTick);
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
				mainOnly[n] = false;
				pooled[n] = 0;
				n++;
			}
		}
		if (n < slotCount) Arrays.fill(slots, n, slotCount, null);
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
		return ok;
	}

	/**
	 * Обход шага 0 для одного трекера (поток пула): номер в фазе, «сдвинулся» VMP, сброс признаков; возвращает чанк по
	 * текущей позиции сущности. Общего не меняет, кроме номера фазы в самом трекере (его пишет только этот поток).
	 */
	private long step0One(ChunkMap.TrackedEntity t, int i, int ep) {
		Entity entity = ((TrackerSlot) t).rozbThreads$entity();
		long pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(entity).pack();
		((TrackerSlot) t).rozbThreads$slot(ep, i);
		trackerMoved[i] = ((EntityTrackerExtension) t).isPositionUpdated();
		effRange[i] = 0;
		tickRange[i] = 0;
		mainOnly[i] = false;
		pooled[i] = 0;
		return pos;
	}

	/** Обновление карты VMP у сменивших чанк — обходом карты, как в {@code tick0} VMP (главный поток). */
	private void updateMapAll(TrackerNearbyAccess acc, AreaMap<ChunkMap.TrackedEntity> areaMap,
			Reference2LongOpenHashMap<ChunkMap.TrackedEntity> t2c) {
		for (Iterator<Reference2LongMap.Entry<ChunkMap.TrackedEntity>> it = t2c.reference2LongEntrySet().iterator(); it.hasNext(); ) {
			Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
			ChunkPos pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(((TrackerSlot) e.getKey()).rozbThreads$entity());
			if (pos.pack() != e.getLongValue()) {
				areaMap.update(e.getKey(), pos.x(), pos.z(), acc.rozbThreads$getChunkViewDistance(e.getKey()));
				e.setValue(pos.pack());
			}
		}
	}

	void ensureSlots(int n, TrackerPoolTick poolTick) {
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
		poolTick.ensure(c);
		seen = Arrays.copyOf(seen, c);
		order = Arrays.copyOf(order, c);
	}

	void ensurePlayers(int n) {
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

	/**
	 * Игроки — тяжёлые первыми (вес — набор VMP игрока с прошлого тика): хвост шага короче; {@code computePlayer}
	 * пишет только список своего игрока, отметки трекеров — одинаковые значения, так что порядок задач на итог не влияет.
	 */
	void preparePlayerOrder() {
		for (int p = 0; p < playerCount; p++) playerWeight[p] = sets[p].size();
		stepOrder.heavyFirst(playerWeight, playerCount, playerOrder);
	}

	void cleanupAfterTick(boolean parallel) {
		if (!parallel && slotCount > 0) {
			Arrays.fill(slots, 0, slotCount, null);
			slotCount = 0;
		}
		for (int p = 0; p < playerCount; p++) acts[p].clear();
	}

	void clearOnAbandon() {
		slots = new ChunkMap.TrackedEntity[0];
		slotCount = 0;
		acts = new PlayerActions[0];
	}

	/**
	 * После тика фаза не держит игроков: иначе последние вышедшие ({@code ServerPlayer} с соединением) жили бы в
	 * массивах фазы до следующего параллельного тика, а в пустом мире — без срока.
	 */
	void forgetPlayers() {
		Arrays.fill(players, 0, Math.min(playerCount, players.length), null);
		Arrays.fill(sets, 0, Math.min(playerCount, sets.length), null);
		playerCount = 0;
	}
}
