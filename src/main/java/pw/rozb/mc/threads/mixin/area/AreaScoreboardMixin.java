package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Этап 2.2: карта очков табло по именам . Запись очков из потока области
 * (ванильные критерии — на барьере, ниже; остаются чужие моды) заводит в ней строку держателя; строки разных
 * держателей — из разных областей одновременно. Команды
 * и {@code entityRemoved} идут главным потоком (последний — на барьере).
 *
 * <p>Очки по критериям ({@code forAllObjectives}: убийства и смерти, команда убийцы, критерии статистики) пишет только
 * {@code ServerPlayer}, и держатель — игрок, который может стоять где угодно: засчитать ему два потока областей могут
 * одновременно ({@code Score} — чтение, сложение и запись), а {@code ServerScoreboard} рассылает пакет всем. Из потока
 * области запись по критериям уходит на барьер целиком. Команда убийцы для критериев «убил команду» читается в фазе —
 * как и остальное чтение команд ({@code AreaTeamsMixin}).
 */
// тип значения карты (PlayerScores) в ваниле не публичный — в миксине он Object, дженерики в байткоде стираются
@Mixin(Scoreboard.class)
public abstract class AreaScoreboardMixin {
	@Shadow
	@Final
	@Mutable
	private Map<String, Object> playerScores;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrentScores(CallbackInfo ci) {
		playerScores = new ConcurrentHashMap<>(playerScores);
	}

	@WrapMethod(method = "forAllObjectives", require = 1)
	private void rozbThreads$scoresLater(ObjectiveCriteria criteria, ScoreHolder name, Consumer<ScoreAccess> operation,
		Operation<Void> original) {
		if (!AreaBarrier.worker()) {
			original.call(criteria, name, operation);
			return;
		}
		AreaBarrier.data(() -> original.call(criteria, name, operation));
	}
}
