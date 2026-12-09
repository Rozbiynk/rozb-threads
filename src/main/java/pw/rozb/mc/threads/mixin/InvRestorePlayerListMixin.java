package pw.rozb.mc.threads.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.save.InvRestoreCache;

/**
 * Очистка сжатого кэша снапшотов игрока в {@link InvRestoreCache} сразу после его выхода ({@code PlayerList.remove}),
 * чтобы память не держалась в куче до очередного цикла GC. Priority 1100 ставит перехват строго после
 * {@code PlayerListMixin} из {@code player-data-api} (priority 500).
 */
@Mixin(value = PlayerList.class, priority = 1100)
public abstract class InvRestorePlayerListMixin {
	@Inject(method = "remove(Lnet/minecraft/server/level/ServerPlayer;)V", at = @At("TAIL"))
	private void rozbThreads$invRestoreRemove(ServerPlayer player, CallbackInfo ci) {
		if (player != null) {
			InvRestoreCache.onPlayerRemoved(player.getUUID());
		}
	}
}
