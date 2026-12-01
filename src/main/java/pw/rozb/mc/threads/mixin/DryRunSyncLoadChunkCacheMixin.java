package pw.rozb.mc.threads.mixin;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.dryrun.SyncLoadProbe;
import pw.rozb.mc.threads.dryrun.SyncLoadStats;

import java.util.concurrent.CompletableFuture;

/**
 * Счётчик загрузок из тика (сухой прогон, перед этапом 2): точки в {@code ServerChunkCache}. Логика — в
 * {@link SyncLoadProbe}; ставится только с {@code "dryRun": true} и {@code -Drozb.threads.dryrun.syncLoads=true}.
 *
 * <p>Что в этой сборке стоит в {@code getChunk}: тело целиком заменяет Lithium ({@code @Overwrite}: кэш на 4 чанка, затем
 * готовое будущее holder, затем тикет и {@code runDistanceManagerUpdates} или {@code managedBlock}); C2ME
 * ({@code rewrites-chunk-system}) и Async вставляют HEAD-обработчики, которые на чужих потоках отдают готовый чанк из
 * holder, а у Async — ещё и ждут неготовый (задача главному потоку и парковка). ServerCore {@code reduce-sync-loads}
 * заменяет часть вызовов выше по стеку на {@code getChunkNow} — до {@code getChunk} они не доходят.
 *
 * <p>Поэтому: на главном потоке HEAD и RETURN обрамляют вызов, а признаки медленного пути ставят
 * {@code runDistanceManagerUpdates} (здесь) и {@code managedBlock} ({@link DryRunSyncLoadEventLoopMixin}); на чужом потоке
 * HEAD сам проверяет готовность в holder (как {@code tryGetChunk} Async). Приоритет 900 — ниже, чем у C2ME (1000) и Async
 * (1500): HEAD-обработчики идут в порядке применения, наш первый, и отменённые ими вызовы чужих потоков он тоже видит.
 */
@Mixin(value = ServerChunkCache.class, priority = 900)
public abstract class DryRunSyncLoadChunkCacheMixin {
	@Shadow
	@Final
	private Thread mainThread;

	@Shadow
	protected abstract @Nullable ChunkHolder getVisibleChunkIfPresent(long key);

	@Unique
	private static int rozbThreads$status(ChunkStatus s) {
		return s == ChunkStatus.FULL ? SyncLoadStats.ST_FULL
			: s == ChunkStatus.STRUCTURE_STARTS ? SyncLoadStats.ST_STRUCTURE_STARTS : SyncLoadStats.ST_OTHER;
	}

	@Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
		at = @At("HEAD"), require = 0)
	private void rozbThreads$syncHead(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
		if (SyncLoadProbe.stats == null) return;
		if (Thread.currentThread() == mainThread) {
			SyncLoadProbe.head(x, z, rozbThreads$status(status), load);
			return;
		}
		SyncLoadProbe.offCall();
		ChunkHolder h = getVisibleChunkIfPresent(ChunkPos.pack(x, z));
		if (h != null && h.getChunkIfPresent(status) != null) return;
		SyncLoadProbe.offMiss(x, z, rozbThreads$status(status), load);
	}

	@Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
		at = @At("RETURN"), require = 0)
	private void rozbThreads$syncReturn(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
		if (SyncLoadProbe.stats == null || Thread.currentThread() != mainThread) return;
		SyncLoadProbe.ret(cir.getReturnValue() == null);
	}

	@Inject(method = "runDistanceManagerUpdates()Z", at = @At("HEAD"), require = 0)
	private void rozbThreads$syncTicket(CallbackInfoReturnable<Boolean> cir) {
		if (SyncLoadProbe.stats == null || Thread.currentThread() != mainThread) return;
		SyncLoadProbe.ticket();
	}

	/** Будущее, созданное главным потоком не из своего {@code getChunk}: задача потока пула Async или {@code getChunkFuture}. */
	@Inject(method = "getChunkFutureMainThread(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Ljava/util/concurrent/CompletableFuture;",
		at = @At("RETURN"), require = 0)
	private void rozbThreads$syncFuture(int x, int z, ChunkStatus status, boolean load,
			CallbackInfoReturnable<CompletableFuture<ChunkResult<ChunkAccess>>> cir) {
		if (SyncLoadProbe.stats == null || Thread.currentThread() != mainThread || SyncLoadProbe.depth() > 0) return;
		SyncLoadProbe.mainFuture(x, z, rozbThreads$status(status), cir.getReturnValue());
	}
}
