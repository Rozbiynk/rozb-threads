package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Этап 2.2: набор чанков к раннему сохранению пополняется из потоков разных областей ({@code setChunkUnsaved} зовёт
 * любая отметка чанка изменённым). Разбирает его главный поток вне фазы, поэтому хватает замка между пишущими.
 */
@Mixin(ChunkMap.class)
public abstract class AreaChunkMapSaveMixin {
	@Unique
	private final Object rozbThreads$unsavedLock = new Object();

	@WrapMethod(method = "setChunkUnsaved", require = 1)
	private void rozbThreads$lockUnsaved(ChunkPos chunkPos, Operation<Void> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$unsavedLock) {
			original.call(chunkPos);
		}
	}
}
