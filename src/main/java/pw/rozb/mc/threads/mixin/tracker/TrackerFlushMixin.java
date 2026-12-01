package pw.rozb.mc.threads.mixin.tracker;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.tracker.TrackerPool;

/**
 * Этап 1, режим {@code full}: пакеты трекера уходят из рабочих потоков фазы. Ванильный
 * {@code ServerCommonPacketListenerImpl.send} решает «flush = не (suspendFlushingOnServerThread и
 * server.isSameThread())» — с рабочего потока это был бы flush (системный вызов и пробуждение цикла netty) на каждый
 * пакет. Для потоков пула фазы ответ «тот же поток»: пакет ложится в канал без flush (у VMP {@code no_flush} — через
 * {@code lazyExecute}), а один flush на соединение делает ванильный {@code resumeFlushing} в конце
 * {@code tickChildren} — его задача встаёт в очередь цикла netty позже всех пакетов фазы. Пока соединение не в режиме
 * «flush в конце тика» ({@code suspendFlushingOnServerThread = false}), вызов до этой проверки не доходит и поведение
 * прежнее. Ставится только в режиме {@code full}.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class TrackerFlushMixin {
	@WrapOperation(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V",
		require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;isSameThread()Z"))
	private boolean rozbThreads$trackerNoFlush(MinecraftServer server, Operation<Boolean> original) {
		return original.call(server) || TrackerPool.inWorker();
	}
}
