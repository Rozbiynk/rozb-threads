package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.save.AsyncSave;
import pw.rozb.mc.threads.save.SpreadSave;

/**
 * : отличить плановое автосохранение от прочих и разложить время {@code autoSave} по этапам. {@code autoSave} зовут
 * два места {@code tickServer}: счётчик раз в 5 минут и засыпание пустого сервера ({@code pause-when-empty-seconds}).
 * После засыпания тиков нет — растянутый проход не шёл бы, поэтому засыпание сохраняет по ванили: оно узнаётся по тому
 * же условию, что в {@code tickServer} ({@code emptyTicks} дошёл до порога). {@code /save-all} и остановка идут мимо
 * {@code autoSave} — флага нет.
 *
 * <p>{@code @WrapMethod} оборачивает метод целиком и не мешает вставкам внутрь него (Carpet и Carpet TIS Addition
 * отмечают в {@code autoSave} начало и конец этапа для своих профилировщиков).
 */
@Mixin(MinecraftServer.class)
public abstract class AutosaveServerMixin implements SpreadSave.ServerHook {
	@Shadow
	private int emptyTicks;

	@Shadow
	protected abstract int pauseWhenEmptySeconds();

	@WrapMethod(method = "autoSave", require = 1)
	private void rozbThreads$markPlanned(Operation<Void> original) {
		int threshold = pauseWhenEmptySeconds() * 20;
		boolean planned = !(threshold > 0 && emptyTicks >= threshold);
		SpreadSave.beginAutoSave(planned);
		boolean offload = AsyncSave.beginAutoSave(planned);
		try {
			original.call();
		} finally {
			AsyncSave.endAutoSave(offload);
			SpreadSave.endAutoSave();
		}
	}

	@Inject(method = {"saveEverything(ZZZ)Z", "saveAllChunks(ZZZ)Z"}, at = @At("HEAD"), require = 1)
	private void rozbThreads$manualSaveBarrier(boolean suppressLogs, boolean flush, boolean force,
			CallbackInfoReturnable<Boolean> cir) {
		if (!AsyncSave.inOffload()) AsyncSave.drain();
	}

	@Inject(method = "stopServer()V", at = @At("HEAD"), require = 1)
	private void rozbThreads$stopBarrier(CallbackInfo ci) {
		AsyncSave.drain();
	}

	@WrapOperation(method = "saveEverything",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;saveAll()V"), require = 1)
	private void rozbThreads$timePlayersSave(PlayerList players, Operation<Void> original) {
		if (!SpreadSave.inAutoSave()) {
			original.call(players);
			return;
		}
		long t = Util.getNanos();
		try {
			original.call(players);
		} finally {
			SpreadSave.addPlayersNanos(Util.getNanos() - t);
		}
	}
}
