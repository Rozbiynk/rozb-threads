package pw.rozb.mc.threads.mixin;

import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.save.InvRestoreCache;

/**
 * Отметка входа игрока ({@code PlayerList.placeNewPlayer}), чтобы {@link InvRestoreCache} кэшировал данные только
 * подключающихся и онлайн-игроков, не удерживая в кэше оффлайн-просмотры ({@code /invrestore list}). Priority 400
 * ставит перехват строго до {@code PlayerListMixin} из {@code player-data-api} (priority 500).
 */
@Mixin(value = PlayerList.class, priority = 400)
public abstract class InvRestoreJoinMixin {
	@Inject(method = "placeNewPlayer", at = @At("HEAD"))
	private void rozbThreads$invRestoreBeginJoin(Connection connection, ServerPlayer player, CommonListenerCookie cookie,
			CallbackInfo ci) {
		if (player != null) InvRestoreCache.beginJoin(player.getUUID());
	}

	@Inject(method = "placeNewPlayer", at = @At("RETURN"))
	private void rozbThreads$invRestoreEndJoin(Connection connection, ServerPlayer player, CommonListenerCookie cookie,
			CallbackInfo ci) {
		if (player != null) InvRestoreCache.endJoin(player.getUUID());
	}
}
