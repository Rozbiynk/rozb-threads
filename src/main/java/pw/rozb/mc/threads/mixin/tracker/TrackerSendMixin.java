package pw.rozb.mc.threads.mixin.tracker;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.tracker.TrackerPhase;

import java.util.function.Predicate;

/**
 * Этап 1, тик трекеров в пуле: пока рабочий поток фазы выполняет {@code tryTick} трекера, рассылка зрителям не идёт, а
 * складывается в буфер фазы — отправит её главный поток в порядке VMP ({@code TrackerPhase.replayPooled}); рабочий,
 * доделывающий тик после таймаута шага, рассылку выбрасывает ({@code SendRoute}). Вне шага «тик трекеров» (и в любом
 * другом потоке) методы работают как обычно: проверка класса потока и одного статического поля.
 * {@code sendToTrackingPlayersAndSelf} перехватывается целиком, до его внутреннего {@code sendToTrackingPlayers}.
 */
@Mixin(ChunkMap.TrackedEntity.class)
public abstract class TrackerSendMixin {
	@Inject(method = "sendToTrackingPlayers", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$bufferTracking(Packet<? super ClientGamePacketListener> packet, CallbackInfo ci) {
		if (TrackerPhase.bufferTracking(this, packet)) ci.cancel();
	}

	@Inject(method = "sendToTrackingPlayersAndSelf", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$bufferSelf(Packet<? super ClientGamePacketListener> packet, CallbackInfo ci) {
		if (TrackerPhase.bufferSelf(this, packet)) ci.cancel();
	}

	@Inject(method = "sendToTrackingPlayersFiltered", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$bufferFiltered(Packet<? super ClientGamePacketListener> packet, Predicate<ServerPlayer> filter, CallbackInfo ci) {
		if (TrackerPhase.bufferFiltered(this, packet, filter)) ci.cancel();
	}
}
