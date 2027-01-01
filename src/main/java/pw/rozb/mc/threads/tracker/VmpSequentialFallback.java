package pw.rozb.mc.threads.tracker;

import com.ishland.vmp.common.maps.AreaMap;
import com.ishland.vmp.common.playerwatching.EntityTrackerExtension;
import com.ishland.vmp.common.playerwatching.ServerPlayerEntityExtension;
import com.ishland.vmp.mixins.access.IThreadedAnvilChunkStorageEntityTracker;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import it.unimi.dsi.fastutil.objects.Reference2LongMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.level.ChunkPos;
import pw.rozb.mc.threads.mixin.tracker.TrackerNearbyAccess;
import pw.rozb.mc.threads.vmpfix.FarSyncCheck;

import java.util.Set;
import java.util.function.Predicate;

/**
 * Последовательный порт {@code NearbyEntityTracking.tick0} VMP для отказа и обхода карантинных трекеров.
 */
final class VmpSequentialFallback {
	private VmpSequentialFallback() {
	}

	/**
	 * Порт {@code NearbyEntityTracking.tick0} VMP целиком; {@code skip} — трекеры в карантине: их не тикают, не меняют
	 * им зрителей и не трогают в наборах игроков (в {@code areaMap} они при этом остаются как есть).
	 */
	static void runTick(TrackerNearbyAccess acc, TrackerStaging st, TrackerCheck check, boolean checkBroken,
			ChunkMap.DistanceManager dm, Predicate<ChunkMap.TrackedEntity> skip, boolean farSync) {
		acc.rozbThreads$ticketManager(dm);
		st.release(check, checkBroken);
		st.positionAll(dm);
		st.sequential(skip, farSync);
		AreaMap<ChunkMap.TrackedEntity> area = acc.rozbThreads$areaMap();
		for (var it = acc.rozbThreads$tracker2ChunkPos().reference2LongEntrySet().iterator(); it.hasNext(); ) {
			Reference2LongMap.Entry<ChunkMap.TrackedEntity> e = it.next();
			ChunkPos pos = TrackerNearbyAccess.rozbThreads$getEntityChunkPos(((TrackerSlot) e.getKey()).rozbThreads$entity());
			if (pos.pack() != e.getLongValue()) {
				area.update(e.getKey(), pos.x(), pos.z(), acc.rozbThreads$getChunkViewDistance(e.getKey()));
				e.setValue(pos.pack());
			}
		}
		runLoop(acc, dm, skip, false, farSync);
	}

	/** Цикл по игрокам из {@code tick0} VMP (после шага 0), дословно; без массивов фазы. */
	static void runLoop(TrackerNearbyAccess acc, ChunkMap.DistanceManager dm, Predicate<ChunkMap.TrackedEntity> skip,
			boolean allMoved, boolean farSync) {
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

	/** Игрок в {@code seenBy} трекера зоны, а трекера нет в его наборе VMP — снять пару (после {@code ownError}). */
	static void ghostSweep(TrackerNearbyAccess acc, Predicate<ChunkMap.TrackedEntity> skip) {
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

	private static void handle(ChunkMap.DistanceManager dm, ServerPlayer player, boolean moved, ChunkMap.TrackedEntity t,
			ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity> tickList, boolean farSync) {
		SectionPos sp = ((IThreadedAnvilChunkStorageEntityTracker) t).getTrackedSection();
		if (tickList.add(t) && (dm.inEntityTickingRange(ChunkPos.pack(sp.x(), sp.z()))
				|| farSync && FarSyncCheck.markIfDue(t))) {
			((EntityTrackerExtension) t).tryTick();
		}
		if (moved || ((EntityTrackerExtension) t).isPositionUpdated()) t.updatePlayer(player);
	}
}
