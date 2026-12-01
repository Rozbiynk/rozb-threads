package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.dryrun.SyncLoadProbe;

import java.util.function.BooleanSupplier;

/**
 * Счётчик загрузок из тика: ожидание главного потока в {@code managedBlock}. Внутри {@code getChunk} — признак «ждал»
 * со временем; вне его — ожидание очереди чанков ({@code getChunkFuture} и т. п.), только у исполнителя
 * {@code ServerChunkCache} (ожидание следующего тика у {@code MinecraftServer} — не наше). Условие, уже выполненное на
 * входе, не считается: ванильный {@code getChunk} зовёт ожидание всегда, Lithium — только для неготового будущего.
 * {@code managedBlock} не горячий, обёртка целиком допустима.
 */
@Mixin(BlockableEventLoop.class)
public abstract class DryRunSyncLoadEventLoopMixin {
	@WrapMethod(method = "managedBlock(Ljava/util/function/BooleanSupplier;)V", require = 0)
	private void rozbThreads$syncBlock(BooleanSupplier done, Operation<Void> original) {
		if (SyncLoadProbe.stats == null || !SyncLoadProbe.isMain()) {
			original.call(done);
			return;
		}
		boolean chunkQueue = getClass().getName().endsWith("ServerChunkCache$MainThreadExecutor");
		int d = SyncLoadProbe.blockEnter(done.getAsBoolean(), chunkQueue);
		if (d == -2) {
			original.call(done);
			return;
		}
		long t = System.nanoTime();
		try {
			original.call(done);
		} finally {
			SyncLoadProbe.blockExit(d, System.nanoTime() - t);
		}
	}
}
