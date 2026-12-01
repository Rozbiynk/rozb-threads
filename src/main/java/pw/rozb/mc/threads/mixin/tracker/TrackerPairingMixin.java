package pw.rozb.mc.threads.mixin.tracker;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.HandlersLock;
import pw.rozb.mc.threads.tracker.TrackerPool;

/**
 * Этап 1, режим {@code full}: начало и конец отслеживания пары из рабочего потока фазы — под общим замком
 * обработчиков. Внутри {@code addPairing}/{@code removePairing} идут чужие слушатели: события Fabric
 * {@code EntityTrackingEvents.START/STOP_TRACKING} (emotecraft, синхронизация вложений fabric-data-attachment),
 * {@code Entity.startSeenByPlayer} (полосы боссов), хуки polymer — их потокобезопасность не разбиралась (план, решение
 * 17). Обёртка снаружи ловит и чужие внедрения в эти методы. Замок берёт любой поток, пока идёт шаг пула (главный
 * поток тоже берёт куски шагов 2–3), и любой поток после таймаута; вне шагов главный работает один и замка не берёт.
 * Ставится только в режиме {@code full}.
 */
@Mixin(ServerEntity.class)
public abstract class TrackerPairingMixin {
	@WrapMethod(method = "addPairing(Lnet/minecraft/server/level/ServerPlayer;)V", require = 0)
	private void rozbThreads$addPairing(ServerPlayer player, Operation<Void> original) {
		if (!TrackerPool.handlersNeedLock()) {
			original.call(player);
			return;
		}
		HandlersLock.GLOBAL.lock();
		try {
			original.call(player);
		} finally {
			HandlersLock.GLOBAL.unlock();
		}
	}

	@WrapMethod(method = "removePairing(Lnet/minecraft/server/level/ServerPlayer;)V", require = 0)
	private void rozbThreads$removePairing(ServerPlayer player, Operation<Void> original) {
		if (!TrackerPool.handlersNeedLock()) {
			original.call(player);
			return;
		}
		HandlersLock.GLOBAL.lock();
		try {
			original.call(player);
		} finally {
			HandlersLock.GLOBAL.unlock();
		}
	}
}
