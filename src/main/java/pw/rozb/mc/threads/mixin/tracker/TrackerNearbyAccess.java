package pw.rozb.mc.threads.mixin.tracker;

import com.ishland.vmp.common.maps.AreaMap;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Этап 1: доступ к закрытым полям и методам трекера VMP ({@code NearbyEntityTracking}, версия 0.2.0+beta.7.236).
 * {@code @Pseudo}: без VMP миксин молча пропускается; применился ли он, видно по тому, реализует ли класс VMP этот
 * интерфейс (проверка при старте сервера). {@code stagingTrackers} — набор закрытых записей {@code StagedTracker},
 * поэтому тип без параметра.
 */
@Pseudo
@Mixin(targets = "com.ishland.vmp.common.playerwatching.NearbyEntityTracking")
public interface TrackerNearbyAccess {
	@Accessor("areaMap")
	AreaMap<ChunkMap.TrackedEntity> rozbThreads$areaMap();

	@Accessor("playerTrackers")
	Reference2ReferenceLinkedOpenHashMap<ServerPlayer, ReferenceLinkedOpenHashSet<ChunkMap.TrackedEntity>> rozbThreads$playerTrackers();

	@Accessor("tracker2ChunkPos")
	Reference2LongOpenHashMap<ChunkMap.TrackedEntity> rozbThreads$tracker2ChunkPos();

	@Accessor("stagingTrackers")
	ObjectLinkedOpenHashSet<?> rozbThreads$stagingTrackers();

	@Accessor("ticketManager")
	void rozbThreads$ticketManager(ChunkMap.DistanceManager dm);

	@Accessor("ticks")
	AtomicLong rozbThreads$ticks();

	@Invoker("addEntityTrackerAreaMap")
	void rozbThreads$addEntityTrackerAreaMap(ChunkMap.TrackedEntity tracker);

	@Invoker("getChunkViewDistance")
	int rozbThreads$getChunkViewDistance(ChunkMap.TrackedEntity tracker);

	@Invoker("getEntityChunkPos")
	static ChunkPos rozbThreads$getEntityChunkPos(Entity entity) {
		throw new AssertionError("миксин TrackerNearbyAccess не применился");
	}
}
