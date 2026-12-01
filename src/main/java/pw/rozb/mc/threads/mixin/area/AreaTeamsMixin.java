package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.world.scores.PlayerTeam;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaTeams;

/**
 * Этап 2.2: команды табло из потока области (у Async — AxalotLDev/Async#194). В фазе в команду
 * пишет превращение моба ({@code ConversionType.convertCommon}: зомби-житель ↔ житель, скелет → зимогор и другие —
 * новый моб входит в команду старого) и моб из NBT с тегом {@code Team}. {@code teamsByPlayer} и
 * {@code PlayerTeam.players} — обычные карта и множество, а {@code ServerScoreboard} ещё и рассылает пакет всем
 * игрокам. Запись откладывается на барьер в очередь появления и исчезновения сущностей: порядок с удалением старого
 * моба ({@code entityRemoved}, та же очередь) сохраняется. Чтение команд в фазе ({@code getPlayersTeam} в
 * {@code isAlliedTo}) безопасно: писать в фазе больше некому — команды и пакеты главный поток исполняет в точке
 * безопасности, когда потоки стоят. Новый моб до конца тика без команды — один тик выбора целей. Что обработчики
 * вшиты, проверяет при старте {@code AreaStartupCheck}.
 */
@Mixin(ServerScoreboard.class)
public abstract class AreaTeamsMixin {
	@WrapMethod(method = "addPlayerToTeam", require = 1)
	private boolean rozbThreads$addLater(String player, PlayerTeam team, Operation<Boolean> original) {
		if (!AreaBarrier.worker()) return original.call(player, team);
		ServerScoreboard self = (ServerScoreboard) (Object) this;
		// к барьеру команду могли удалить (команда в точке безопасности): тогда держатель в неё не идёт
		AreaBarrier.tracking(AreaTeams.addLater(self::getPlayerTeam, team.getName(), team, () -> original.call(player, team)));
		// вызывающие в фазе (превращение, чтение NBT) ответ не смотрят; ваниль отвечает false, только если уже в команде
		return true;
	}

	@WrapMethod(method = "removePlayerFromTeam(Ljava/lang/String;Lnet/minecraft/world/scores/PlayerTeam;)V", require = 1)
	private void rozbThreads$removeLater(String player, PlayerTeam team, Operation<Void> original) {
		if (!AreaBarrier.worker()) {
			original.call(player, team);
			return;
		}
		ServerScoreboard self = (ServerScoreboard) (Object) this;
		// к барьеру держатель мог уже уйти из команды (ваниль тогда бросает IllegalStateException)
		AreaBarrier.tracking(AreaTeams.removeLater(self::getPlayersTeam, player, team, () -> original.call(player, team)));
	}
}
