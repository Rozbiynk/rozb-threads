package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.maps.AreaMap;
import com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorage;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;
import pw.rozb.mc.threads.vmpfix.FarSyncCheck;

import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * Шаг 1 (рабочие потоки, только чтение): вычисление списков действий игроков и зоны тика трекеров для
 * {@link TrackerPhase}.
 */
final class TrackerVisibility {
	private final ChunkMap chunkMap;
	private final TrackerSlots s;

	private AreaMap<ChunkMap.TrackedEntity> areaMap;
	private ChunkMap.DistanceManager dm;
	private int epoch;
	private boolean markSeen;
	private boolean lazyMainOnly;
	private boolean farSync;
	/** Рабочие шага 1 бросают работу (таймаут: главный уже доделывает тик сам). */
	private volatile boolean abort;

	TrackerVisibility(ChunkMap chunkMap, TrackerSlots s) {
		this.chunkMap = chunkMap;
		this.s = s;
	}

	void prepare(AreaMap<ChunkMap.TrackedEntity> areaMap, ChunkMap.DistanceManager dm, int epoch, boolean farSync) {
		this.areaMap = areaMap;
		this.dm = dm;
		this.epoch = epoch;
		this.farSync = farSync;
	}

	void configureStep1(boolean markSeen, boolean lazyMainOnly) {
		this.markSeen = markSeen;
		this.lazyMainOnly = lazyMainOnly;
	}

	void abort() {
		abort = true;
	}

	void computePlayer(int p) {
		ServerPlayer player = s.players[p];
		ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> set = s.sets[p];
		PlayerActions a = s.acts[p];
		a.clear();
		Set<ChunkMap.TrackedEntity> current = areaMap.getObjectsInRange(
			TrackerNearbyAccess.rozbThreads$getEntityChunkPos(player).pack());
		boolean moved = ((ServerPlayerEntityExtension) player).vmpTracking$isPositionUpdated();
		a.moved(moved);
		Vec3 pp = player.position();
		int view = ((IThreadedAnvilChunkStorage) chunkMap).invokeGetViewDistance(player) * 16;
		ServerGamePacketListenerImpl conn = player.connection;
		int guard = 0, matches = 0;
		for (ObjectListIterator<ChunkMap.TrackedEntity> it = set.iterator(); it.hasNext(); ) {
			ChunkMap.TrackedEntity t = it.next();
			if ((++guard & 255) == 0 && abort) throw new CancellationException("фаза трекера отменена");
			if (current.contains(t)) {
				matches++;
				int slot = slotOf(t);
				a.handle(slot, false, needUpdate(t, slot, player, pp, view, conn, moved));
			} else {
				a.remove(t);
			}
		}
		// VMP хранит уникальные ссылки. Если вся зона уже встречена, добавлений нет.
		if (matches == current.size()) return;
		for (ChunkMap.TrackedEntity t : current) {
			if ((++guard & 255) == 0 && abort) throw new CancellationException("фаза трекера отменена");
			if (set.contains(t)) continue;
			int slot = slotOf(t);
			a.handle(slot, true, needUpdate(t, slot, player, pp, view, conn, moved));
		}
	}

	private int slotOf(ChunkMap.TrackedEntity t) {
		int slot = ((TrackerSlot) t).rozbThreads$slot(epoch);
		if (slot < 0) throw new IllegalStateException("трекер из зоны VMP без номера фазы (areaMap и tracker2ChunkPos разошлись)");
		// гонка безвредна: все пишут одно значение; сначала чтение — общая строка кэша почти не пишется
		if (markSeen && s.seen[slot] != epoch) {
			s.seen[slot] = epoch;
			// «только главный» — тем же потоком после отметки: главный читает его после барьера только у отмеченных. Двое,
			// встретившие трекер разом, считают одно и то же (сущности в фазе никто не меняет) — гонка безвредна
			if (lazyMainOnly) s.mainOnly[slot] = TrackerRuntime.mainOnly(((TrackerSlot) t).rozbThreads$entity());
		}
		// зона тика — заранее, для главного потока (см. tickDue(int)); гонка безвредна, как у effRange
		if (s.tickRange[slot] == TrackerReplay.RANGE_UNKNOWN) s.tickRange[slot] = rangeOf(t);
		return slot;
	}

	/**
	 * Нужен ли паре {@code updatePlayer}: у VMP он зовётся, если сдвинулся игрок или трекер; здесь — только если
	 * при этом видимость по формуле {@code updatePlayer} разошлась с {@code seenBy} (иначе вызов ничего не меняет).
	 */
	private boolean needUpdate(ChunkMap.TrackedEntity t, int slot, ServerPlayer player, Vec3 pp, int view,
			ServerGamePacketListenerImpl conn, boolean moved) {
		if (!moved && !s.trackerMoved[slot]) return false;
		Entity e = ((TrackerSlot) t).rozbThreads$entity();
		if (e == player) return false;
		boolean have = ((TrackerSlot) t).rozbThreads$seenBy().contains(conn);
		int r = s.effRange[slot];
		if (r == 0) {
			// гонка безвредна: все потоки считают одно и то же значение, запись int атомарна
			r = ((IThreadedAnvilChunkStorageEntityTracker) t).invokeGetMaxTrackDistance();
			s.effRange[slot] = r == 0 ? -1 : r;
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

	/**
	 * Зона тика трекера с номером {@code slot}, посчитанная в шаге 1 ({@link #slotOf}); главный поток, после барьера.
	 */
	boolean inTickingRange(int slot) {
		byte r = s.tickRange[slot];
		return r == TrackerReplay.RANGE_UNKNOWN ? inTickingRange(s.slots[slot]) : r == TrackerReplay.RANGE_IN;
	}

	/**
	 * Тикать ли трекер с номером {@code slot} при первой встрече (главный поток или рабочий, которому трекер принадлежит
	 * в шаге): чанк в зоне тика ({@link #inTickingRange(int)}) или, с {@link #farSync}, вне зоны с отставшей позицией
	 * (шаг 1) и зрителями сейчас — тогда {@code needsSync} ставится здесь, отметка — {@code RANGE_FAR_TICKED}. Зовётся
	 * один раз на трекер за тик.
	 */
	boolean tickDue(int slot) {
		byte r = s.tickRange[slot];
		if (r == TrackerReplay.RANGE_UNKNOWN) r = rangeOf(s.slots[slot]);
		if (r == TrackerReplay.RANGE_IN) return true;
		if (r != TrackerReplay.RANGE_FAR) return false;
		ChunkMap.TrackedEntity t = s.slots[slot];
		if (!FarSyncCheck.viewed(t)) return false;
		FarSyncCheck.mark(t);
		s.tickRange[slot] = TrackerReplay.RANGE_FAR_TICKED;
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
}
