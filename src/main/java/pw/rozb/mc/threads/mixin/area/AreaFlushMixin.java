package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: пакеты из потоков областей . Ванильный {@code send} вне
 * главного потока делает flush на каждый пакет — системный вызов и пробуждение цикла netty. Для потока области ответ
 * «тот же поток»: пакет ложится в канал без flush, один flush на соединение делает ванильный {@code resumeFlushing} в
 * конце тика (тот же приём, что у фазы трекера этапа 1).
 */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class AreaFlushMixin {
	@WrapOperation(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V",
		require = 0, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;isSameThread()Z"))
	private boolean rozbThreads$areaNoFlush(MinecraftServer server, Operation<Boolean> original) {
		return original.call(server) || AreaBarrier.worker();
	}
}
