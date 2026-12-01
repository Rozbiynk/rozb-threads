package pw.rozb.mc.threads;

import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.event.EventBus;
import net.luckperms.api.event.context.ContextUpdateEvent;
import net.luckperms.api.event.group.GroupDataRecalculateEvent;
import net.luckperms.api.event.user.UserDataRecalculateEvent;
import net.minecraft.server.level.ServerPlayer;

/**
 * Подписка кэша прав Axiom на события LuckPerms. Класс трогает API LuckPerms, поэтому загружается, только если мод
 * {@code luckperms} есть ({@code RozbThreads} проверяет до вызова): без LuckPerms rozb-threads работает, кэш тогда
 * сбрасывается лишь по сроку, входу, выходу и смене мира. События приходят из пула LuckPerms — кэш потокобезопасен.
 */
final class LuckPermsHook {
	private LuckPermsHook() {
	}

	static void subscribe() {
		EventBus bus = LuckPermsProvider.get().getEventBus();
		// права игрока пересчитаны (выдача и снятие права, группы игроку, вход)
		bus.subscribe(UserDataRecalculateEvent.class, e -> AxiomPerms.invalidate(e.getUser().getUniqueId()));
		// права группы: пользователям событие не приходит, а кого задело — не перечислить; сбрасываем всех
		bus.subscribe(GroupDataRecalculateEvent.class, e -> AxiomPerms.invalidateAll());
		// сменился контекст игрока: права с контекстом могли сменить значение. На стенде смена режима игры этого
		// события не дала — права с контекстом gamemode= обновляются по сроку (до секунды)
		bus.subscribe(ContextUpdateEvent.class, e -> e.getSubject(ServerPlayer.class)
			.ifPresent(p -> AxiomPerms.invalidate(p.getUUID())));
	}
}
