package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.ThreadsProps;
import pw.rozb.mc.threads.ThreadsState;
import pw.rozb.mc.threads.mixin.tracker.TrackerChunkMapAccess;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Проверка инвариантов фазы трекера (этап 1) — после фазы, на главном потоке, вне замера фазы. В {@code strict}
 * (стенд) — каждый тик, нарушение — запись в {@code ViolationLog} и исключение (его ловит и печатает VMP в
 * {@code ChunkMap.tick}, сервер не падает); в {@code soft} — раз в {@code SOFT_PERIOD} тиков (1200, свойство
 * {@code rozb.threads.tracker.softCheckPeriod}), только счёт.
 *
 * <p>Что сверяется (независимо от устройства фазы, только по структурам VMP, {@code seenBy} и формуле видимости):
 * <ol>
 *   <li>набор VMP игрока = трекеры его зоны в {@code areaMap} (цикл VMP приводит их к равенству в каждом тике);</li>
 *   <li>трекер из {@code entityMap} ровно в одном месте: в зоне VMP ({@code tracker2ChunkPos}) или в staging;</li>
 *   <li>каждое соединение в {@code seenBy} — живого игрока этого мира, не самой сущности, и трекер есть в наборе
 *       VMP этого игрока (иначе «призрак»: пакеты идут, а VMP пару не видит и не снимет);</li>
 *   <li>видимость пары = формула {@code updatePlayer} (расстояние по XZ ≤ min(дальность, прорисовка × 16) и
 *       {@code broadcastToPlayer}): для трекеров staging — у всех игроков мира (VMP перепроверяет их каждый тик);
 *       для трекеров зоны — у пар из наборов, где игрок или трекер сдвинулись в этом тике. Расхождение у неподвижной
 *       пары — не нарушение, а свойство VMP (он такие пары не перепроверяет: смена прорисовки, пассажиров,
 *       невидимости): оно считается отдельно, «отставание VMP».</li>
 * </ol>
 * Сущности, снятые из мира ({@code isRemoved}), и трекеры в карантине в формулу не идут (Async у снятой сущности
 * {@code updatePlayer} пропускает).
 */
final class TrackerCheck {
	/** В {@code soft} (живой) — раз в минуту: полная проверка стоит 3–5 мс на мир с толпой. Свойство JVM для смены. */
	static final int SOFT_PERIOD = Math.max(1, ThreadsProps.intVal(ThreadsProps.TRACKER_SOFT_CHECK_PERIOD, 1200));
	private static final int KEEP_EXAMPLES = 3;

	/**
	 * Итог проверки: число пар, нарушения по видам (вид → число) с примером, отставание VMP (неподвижные пары),
	 * «призраки VMP» (см. {@link #afterPhase}).
	 */
	record Result(long pairs, long violations, Map<String, Long> kinds, List<String> examples, long lag, long vmpGhosts) {
	}

	private final TrackerNearbyAccess acc;
	private final ServerLevel level;
	private final ChunkMap chunkMap;
	private final String dim;
	private int ticks;
	private final IdentityHashMap<ServerPlayer, Boolean> movedP = new IdentityHashMap<>();
	private final IdentityHashMap<ChunkMap.TrackedEntity, Boolean> movedT = new IdentityHashMap<>();
	private long lastWarn;
	/** Кого эта фаза выпустила из staging в зону: наш порт называет сам, исходный путь VMP — по снимкам staging. */
	private final StagingWatch<ChunkMap.TrackedEntity> staging = new StagingWatch<>();
	/** Пары «трекер — игрок», ставшие призраками при выпуске из staging (поведение VMP, не фазы). */
	private final IdentityHashMap<ChunkMap.TrackedEntity, Set<ServerPlayer>> vmpGhosts = new IdentityHashMap<>();

	TrackerCheck(TrackerNearbyAccess acc, ServerLevel level, ChunkMap chunkMap) {
		this.acc = acc;
		this.level = level;
		this.chunkMap = chunkMap;
		this.dim = level.dimension().identifier().getPath();
	}

	boolean due(boolean strict) {
		ticks++;
		return strict || ticks % SOFT_PERIOD == 0;
	}

	/** До фазы: кто сдвинулся (по меркам VMP) — пары с ними фаза обязана перепроверить. */
	void prepare() {
		movedP.clear();
		movedT.clear();
		for (ServerPlayer p : acc.rozbThreads$playerTrackers().keySet()) {
			movedP.put(p, ((ServerPlayerEntityExtension) p).vmpTracking$isPositionUpdated());
		}
		for (ChunkMap.TrackedEntity t : acc.rozbThreads$tracker2ChunkPos().keySet()) {
			movedT.put(t, ((EntityTrackerExtension) t).isPositionUpdated());
		}
	}

	/** Забыть сведения {@link #prepare}: тогда все пары считаются перепроверенными. */
	void forget() {
		movedP.clear();
		movedT.clear();
	}

	/** Наш порт начала {@code tickStaging} выпустил трекер из staging в зону (см. {@link #afterPhase}). */
	void released(ChunkMap.TrackedEntity t) {
		staging.released(t);
	}

	/** Прямо перед исходным путём VMP в этой фазе: там выпуск делает VMP, выпущенных покажет сравнение снимков staging. */
	void beforeOriginal() {
		staging.beforeOriginal(acc.rozbThreads$stagingTrackers(), VmpBridge::stagedTracker);
	}

	/**
	 * После каждой фазы (любым путём): кого VMP выпустил из staging в {@code areaMap}. У VMP выпуск идёт до циклов
	 * staging, поэтому выпущенный трекер в этом тике уже никто не прогоняет по всем игрокам: игрок, который был в его
	 * {@code seenBy} и в этом же тике ушёл из его зоны (телепорт, смерть, портал), остаётся в {@code seenBy}, а в набор
	 * VMP игрока трекер не попадает — пакеты идут, снимать пару некому, пока игрок не вернётся в зону. Это поведение VMP
	 * (тот же призрак — на исходном пути без мода); такие пары считаются отдельно и в нарушения не идут.
	 *
	 * <p>Нужно в любом режиме, не только в {@code strict}: по этому списку {@link #run} отличает призрак VMP от
	 * нарушения — и в {@code soft} (раз в {@link #SOFT_PERIOD} тиков), и по команде. Поэтому учёт идёт каждый тик, но
	 * дёшево: когда выпуск делал наш порт (параллельная фаза и обход карантина), выпущенных называет он сам
	 * ({@link #released}) и staging не обходится; обход остаётся только после исходного пути VMP ({@link StagingWatch}).
	 */
	void afterPhase() {
		Reference2LongOpenHashMap<ChunkMap.TrackedEntity> t2c = acc.rozbThreads$tracker2ChunkPos();
		staging.afterPhase(acc.rozbThreads$stagingTrackers(), VmpBridge::stagedTracker, t2c::containsKey, this::noteGhosts);
	}

	/** Трекер только что выпущен в зону: его зрители, у которых его нет в наборе VMP, — призраки VMP. */
	private void noteGhosts(ChunkMap.TrackedEntity t) {
		var pt = acc.rozbThreads$playerTrackers();
		for (ServerPlayerConnection c : ((TrackerSlot) t).rozbThreads$seenBy().toArray(new ServerPlayerConnection[0])) {
			ServerPlayer p = c.getPlayer();
			var set = p == null ? null : pt.get(p);
			if (set != null && !set.contains(t)) vmpGhosts.computeIfAbsent(t, k -> new ReferenceOpenHashSet<>()).add(p);
		}
	}

	Result run() {
		Map<String, Long> kinds = new LinkedHashMap<>();
		List<String> examples = new ArrayList<>();
		long[] pairs = {0}, lag = {0}, ghosts = {0};
		IdentityHashMap<ChunkMap.TrackedEntity, Set<ServerPlayer>> stillGhosts = new IdentityHashMap<>();
		Reference2ReferenceLinkedOpenHashMap<ServerPlayer, ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity>> pt =
			acc.rozbThreads$playerTrackers();
		Reference2LongOpenHashMap<ChunkMap.TrackedEntity> t2c = acc.rozbThreads$tracker2ChunkPos();
		Set<ChunkMap.TrackedEntity> staged = new ReferenceOpenHashSet<>();
		for (Object o : acc.rozbThreads$stagingTrackers()) staged.add(VmpBridge.stagedTracker(o));

		// 1. набор VMP игрока = его зона
		for (var e : pt.reference2ReferenceEntrySet()) {
			Set<ChunkMap.TrackedEntity> zone = acc.rozbThreads$areaMap().getObjectsInRange(
				TrackerNearbyAccess.rozbThreads$getEntityChunkPos(e.getKey()).pack());
			ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> set = e.getValue();
			boolean same = true;
			for (ChunkMap.TrackedEntity t : zone) {
				if (!set.contains(t) && !TrackerRuntime.quarantined(t)) same = false;
			}
			for (ChunkMap.TrackedEntity t : set) {
				if (!zone.contains(t) && !TrackerRuntime.quarantined(t)) same = false;
			}
			if (!same) add(kinds, examples, "набор VMP игрока не совпадает с его зоной в areaMap", e.getKey().getScoreboardName());
		}

		var entityMap = ((TrackerChunkMapAccess) chunkMap).rozbThreads$entityMap();
		for (ChunkMap.TrackedEntity t : entityMap.values()) {
			if (TrackerRuntime.quarantined(t)) continue;
			TrackerSlot ts = (TrackerSlot) t;
			Entity e = ts.rozbThreads$entity();
			boolean inArea = t2c.containsKey(t), isStaged = staged.contains(t);
			// 2. ровно в одном месте VMP
			if (inArea && isStaged) add(kinds, examples, "трекер и в зоне VMP, и в staging", key(e));
			else if (!inArea && !isStaged) add(kinds, examples, "трекер ни в зоне VMP, ни в staging", key(e));
			// 3. зрители
			Set<ServerPlayerConnection> seen = ts.rozbThreads$seenBy();
			for (ServerPlayerConnection conn : seen.toArray(new ServerPlayerConnection[0])) {
				ServerPlayer p = conn.getPlayer();
				if (p == null || p.connection != conn) {
					add(kinds, examples, "в seenBy соединение, которого нет у живого игрока", key(e));
				} else if (!pt.containsKey(p)) {
					if (p.hasDisconnected() || p.isRemoved() || p.level() != level) {
						// вышел, умер или ушёл в другой мир, а пара осталась: VMP снимает уходящего игрока только с
						// трекеров своего набора и staging (ванильный обход entityMap в removeEntity он подменил пустым),
						// поэтому призрак VMP (см. afterPhase) переживает уход игрока — тоже поведение VMP
						ghosts[0]++;
					} else {
						add(kinds, examples, "в seenBy игрок не из этого мира", key(e));
					}
				} else if (p == e) {
					add(kinds, examples, "сущность в своём seenBy", key(e));
				} else if (inArea && !pt.get(p).contains(t)) {
					Set<ServerPlayer> known = vmpGhosts.get(t);
					if (known != null && known.contains(p)) {
						ghosts[0]++;
						stillGhosts.computeIfAbsent(t, k -> new ReferenceOpenHashSet<>()).add(p);
					} else {
						add(kinds, examples, "призрак: в seenBy, но не в наборе VMP игрока", key(e) + " → " + p.getScoreboardName());
					}
				}
			}
			if (e.isRemoved()) continue;
			// 4. формула видимости
			int range = ((IThreadedAnvilChunkStorageEntityTracker) t).invokeGetMaxTrackDistance();
			Boolean tm = movedT.get(t);
			boolean trackerMoved = tm == null || tm; // не было в зоне до фазы (выпущен из staging) — VMP проверяет все пары
			for (var pe : pt.reference2ReferenceEntrySet()) {
				ServerPlayer p = pe.getKey();
				if (p == e) continue;
				if (!isStaged && !(inArea && pe.getValue().contains(t))) continue;
				pairs[0]++;
				boolean want = visible(e, p, range);
				boolean have = seen.contains(p.connection);
				if (want == have) continue;
				Boolean pm = movedP.get(p);
				boolean playerMoved = pm == null || pm;
				if (isStaged || trackerMoved || playerMoved) {
					add(kinds, examples, (want ? "потерян зритель" : "лишний зритель") + (isStaged ? " (staging)" : "")
						+ ": видимость не совпадает с формулой", key(e) + " → " + p.getScoreboardName());
				} else {
					lag[0]++;
				}
			}
		}
		// призраки VMP, которые разрешились (игрок вернулся в зону, трекер снят), забываются
		vmpGhosts.keySet().retainAll(stillGhosts.keySet());
		for (var e : stillGhosts.entrySet()) vmpGhosts.get(e.getKey()).retainAll(e.getValue());
		long total = 0;
		for (long v : kinds.values()) total += v;
		return new Result(pairs[0], total, kinds, examples, lag[0], ghosts[0]);
	}

	/** Свежая дальность против кэша VMP «на тик» — почему не даёт ложных нарушений, см. {@code TrackerPhase.visible}. */
	private boolean visible(Entity e, ServerPlayer p, int range) {
		Vec3 d = p.position().subtract(e.position());
		int view = ((IThreadedAnvilChunkStorage) chunkMap).invokeGetViewDistance(p);
		double r = Math.min(range, view * 16);
		return d.x * d.x + d.z * d.z <= r * r && e.broadcastToPlayer(p);
	}

	private static String key(Entity e) {
		return EntityType.getKey(e.getType()).getPath() + "#" + e.getId();
	}

	private static void add(Map<String, Long> kinds, List<String> examples, String kind, String where) {
		kinds.merge(kind, 1L, Long::sum);
		if (examples.size() < KEEP_EXAMPLES) examples.add(kind + " (" + where + ")");
	}

	/** Учёт и реакция: счётчики в сводке, нарушения — в {@code ViolationLog}; в {@code strict} — исключение. */
	void report(Result r, boolean strict) {
		TrackerRuntime.stats().checked(r.pairs(), r.violations(), r.lag(), r.vmpGhosts());
		if (r.violations() == 0) return;
		for (var e : r.kinds().entrySet()) ThreadsState.violations().record("трекер " + dim + ": " + e.getKey(), e.getValue());
		long now = System.currentTimeMillis();
		if (now - lastWarn > 5000) {
			lastWarn = now;
			RozbThreads.LOG.warn("Фаза трекера ({}): нарушений инвариантов {} — {}; примеры: {}", dim, r.violations(),
				r.kinds(), r.examples());
		}
		if (strict) {
			throw new IllegalStateException("rozb-threads: нарушения инвариантов трекера (" + dim + "): " + r.violations()
				+ ", " + r.kinds());
		}
	}

	String dim() {
		return dim;
	}
}
