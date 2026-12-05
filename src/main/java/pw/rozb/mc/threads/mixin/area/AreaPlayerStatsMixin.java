package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: статистика игрока из потока области (п. 6). Сущность в области засчитывает игроку
 * убийство (динамит, стрела, приручённый волк: {@code awardKillScore}), урон, разведение и прочее, а игрок может стоять
 * где угодно, и два потока областей — засчитывать ему одновременно. {@code ServerStatsCounter} — обычная карта и
 * множество {@code dirty}, а {@code increment} — чтение, сложение и запись. Все записи статистики идут через эти два
 * метода ({@code Player.awardStat} без счёта и по имени зовут {@code awardStat(Stat, int)}); из потока области они
 * целиком, вместе с очками табло по критерию статистики, уходят на барьер. Очки табло без статистики (убийства, смерти,
 * команды убийцы) закрывает {@code AreaScoreboardMixin}. Читать статистику в фазе безопасно: писать её в фазе больше
 * некому.
 */
@Mixin(ServerPlayer.class)
public abstract class AreaPlayerStatsMixin {
	@WrapMethod(method = "awardStat(Lnet/minecraft/stats/Stat;I)V", require = 1)
	private void rozbThreads$awardLater(Stat<?> stat, int count, Operation<Void> original) {
		if (!AreaBarrier.worker()) {
			original.call(stat, count);
			return;
		}
		AreaBarrier.data(() -> original.call(stat, count));
	}

	@WrapMethod(method = "resetStat(Lnet/minecraft/stats/Stat;)V", require = 1)
	private void rozbThreads$resetLater(Stat<?> stat, Operation<Void> original) {
		if (!AreaBarrier.worker()) {
			original.call(stat);
			return;
		}
		AreaBarrier.data(() -> original.call(stat));
	}
}
