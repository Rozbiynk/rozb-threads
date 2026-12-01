package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.dryrun.DryRunRecorder;

import java.util.function.BooleanSupplier;

/**
 * Сухой прогон: тик сервера целиком (начало и конец сбора, тики считаются по нему) и фазы, которые в области не уходят:
 * сеть с тиком игроков ({@code tickConnection}) и отправка чанков.
 */
@Mixin(MinecraftServer.class)
public abstract class DryRunMinecraftServerMixin {
	@WrapMethod(method = "tickServer(Ljava/util/function/BooleanSupplier;)V", require = 0)
	private void rozbThreads$dryRunServerTick(BooleanSupplier haveTime, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.serverTickStart()) {
			original.call(haveTime);
			return;
		}
		long t = r.now();
		int ph = r.phaseEnter(DryRunRecorder.PHASE_SERVER);
		try {
			original.call(haveTime);
		} finally {
			r.phaseExit(ph);
			r.serverTickEnd(r.now() - t);
		}
	}

	@WrapOperation(method = "tickChildren(Ljava/util/function/BooleanSupplier;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;tickConnection()V"))
	private void rozbThreads$dryRunConnection(MinecraftServer self, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(self);
			return;
		}
		long t = r.now();
		int ph = r.phaseEnter(DryRunRecorder.PHASE_CONNECTION);
		try {
			original.call(self);
		} finally {
			r.phaseExit(ph);
			r.phase(0, DryRunPoint.CONNECTION, r.now() - t);
		}
	}

	@WrapOperation(method = "tickChildren(Ljava/util/function/BooleanSupplier;)V", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/PlayerChunkSender;sendNextChunks("
			+ "Lnet/minecraft/server/level/ServerPlayer;)V"))
	private void rozbThreads$dryRunSendChunks(PlayerChunkSender sender, ServerPlayer player, Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on) {
			original.call(sender, player);
			return;
		}
		long t = r.now();
		try {
			original.call(sender, player);
		} finally {
			r.phase(0, DryRunPoint.SEND_CHUNKS, r.now() - t);
		}
	}
}
