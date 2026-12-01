package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaChunks;

/**
 * Этап 2.2: случайные тики, лёд и снег чанка ({@code ServerLevel.tickChunk}) — по областям. Вызов главного потока из
 * {@code tickChunks} записывается ({@link AreaChunks}), исполняет его поток области.
 */
@Mixin(value = ServerLevel.class, priority = 500)
public abstract class AreaServerLevelChunkMixin {
	@Inject(method = "tickChunk", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$collectTickChunk(LevelChunk chunk, int tickSpeed, CallbackInfo ci) {
		if (AreaChunks.collectTick(chunk, tickSpeed)) ci.cancel();
	}
}
