package pw.rozb.mc.threads.mixin.tracker;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Этап 1: {@code ChunkMap.entityMap} для проверки инвариантов и записи реального типа карты (VMP ставит
 * {@code Int2ObjectLinkedOpenHashMap}, Async — {@code Int2ObjectConcurrentHashMap}, победитель зависит от порядка
 * миксинов). Только чтение, только главный поток.
 */
@Mixin(ChunkMap.class)
public interface TrackerChunkMapAccess {
	@Accessor("entityMap")
	Int2ObjectMap<ChunkMap.TrackedEntity> rozbThreads$entityMap();
}
