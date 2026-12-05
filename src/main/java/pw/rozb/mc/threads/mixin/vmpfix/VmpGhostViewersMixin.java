package pw.rozb.mc.threads.mixin.vmpfix;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.vmpfix.GhostViewers;

/**
 * Исправление {@code fixes.vmpGhostViewers} (только при VMP, выключатель в конфиге; разбор — ):
 * в конце {@code ChunkMap.removeEntity} уходящего игрока — снять его со всех трекеров мира, где он остался в
 * {@code seenBy} (ванильный обход {@code entityMap}, который VMP подменил пустым). В конце, а не вместо подменённого
 * обхода: VMP внутри {@code removeEntity} гоняет свой {@code tick0}, который возвращает уходящего игрока в трекеры
 * staging. Логика — {@link GhostViewers}.
 */
@Mixin(ChunkMap.class)
public abstract class VmpGhostViewersMixin {
	@Shadow
	@Final
	private Int2ObjectMap<ChunkMap.TrackedEntity> entityMap;

	@Inject(method = "removeEntity", at = @At("TAIL"), require = 0)
	private void rozbThreads$dropGhostViewers(Entity entity, CallbackInfo ci) {
		if (entity instanceof ServerPlayer player) GhostViewers.drop(entityMap.values(), player);
	}
}
