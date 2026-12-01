package pw.rozb.mc.threads.mixin.vmpfix;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Set;

/**
 * Исправления VMP ({@code fixes.vmpGhostViewers}, {@code fixes.vmpFarSync}): чтение закрытых полей
 * {@code TrackedEntity} — кто видит сущность, сама сущность и её {@code ServerEntity}. Только чтение; пары снимает
 * ванильный {@code removePlayer}, отправляет ванильный {@code sendChanges}. Отдельно от аксессоров этапа 1
 * ({@code mixin.tracker}): те ставятся только при {@code stages.tracker}.
 */
@Mixin(ChunkMap.TrackedEntity.class)
public interface VmpFixTrackedAccess {
	@Accessor("seenBy")
	Set<ServerPlayerConnection> rozbThreads$fixSeenBy();

	@Accessor("entity")
	Entity rozbThreads$fixEntity();

	@Accessor("serverEntity")
	ServerEntity rozbThreads$fixServerEntity();
}
