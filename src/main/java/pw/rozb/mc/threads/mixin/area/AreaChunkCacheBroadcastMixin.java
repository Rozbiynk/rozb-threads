package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Этап 2.2: набор чанков, изменения блоков которых надо разослать клиентам. Пополняет его каждый {@code setBlock}, в
 * том числе из потоков разных областей; разбирает главный поток после фазы. Сам {@code ChunkHolder} закрыт замком 3×3.
 */
@Mixin(ServerChunkCache.class)
public abstract class AreaChunkCacheBroadcastMixin {
	@Shadow
	@Final
	@Mutable
	private Set<ChunkHolder> chunkHoldersToBroadcast;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrentBroadcastSet(CallbackInfo ci) {
		Set<ChunkHolder> set = ConcurrentHashMap.newKeySet();
		set.addAll(chunkHoldersToBroadcast);
		chunkHoldersToBroadcast = set;
	}
}
