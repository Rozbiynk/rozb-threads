package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.HandlersLock;

/**
 * Этап 2.2: смерть игрока от моба из потока области . Сам игрок закрыт
 * замком 3×3 убийцы, но у смерти есть последствия на весь сервер: сообщение всем, очки табло, статистика. Они идут
 * под общим замком обработчиков — по одному потоку за раз; события и достижения закрыты отдельно, очки табло и
 * статистика уходят на барьер ({@code AreaScoreboardMixin}, {@code AreaPlayerStatsMixin}).
 */
@Mixin(ServerPlayer.class)
public abstract class AreaPlayerDeathMixin {
	@WrapMethod(method = "die", require = 1)
	private void rozbThreads$dieUnderLock(DamageSource source, Operation<Void> original) {
		if (!AreaBarrier.worker()) {
			original.call(source);
			return;
		}
		HandlersLock.GLOBAL.lock();
		try {
			original.call(source);
		} finally {
			HandlersLock.GLOBAL.unlock();
		}
	}
}
