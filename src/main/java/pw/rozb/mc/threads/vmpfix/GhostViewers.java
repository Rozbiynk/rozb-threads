package pw.rozb.mc.threads.vmpfix;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import pw.rozb.mc.threads.RozbThreads;
import pw.rozb.mc.threads.mixin.vmpfix.VmpFixTrackedAccess;

import java.util.Collection;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Исправление {@code fixes.vmpGhostViewers}: игрок ушёл из мира (выход, смерть с возрождением, смена измерения) — снять
 * его со всех трекеров сущностей этого мира, где он остался в {@code seenBy}, ванильным {@code removePlayer} (пакет
 * удаления, {@code removePairing} с событиями Fabric и хуками polymer, отладочные синхронизаторы).
 *
 * <p>Почему остаётся: ванильный {@code ChunkMap.removeEntity} обходит все трекеры и снимает уходящего; VMP подменяет этот
 * обход пустым и снимает игрока только с трекеров своего набора и staging, а затем, там же, синхронно гоняет свой
 * {@code tick0}, в котором staging заново зовёт {@code updatePlayers(level.players())} — уходящий игрок ещё в этом
 * списке ({@code ServerLevel.EntityCallbacks.onTrackingEnd} убирает его из {@code players} после
 * {@code removeEntity}), поэтому он снова попадает в {@code seenBy} всех свежих (младше 200 тиков) сущностей рядом, а
 * снять его больше некому. Обход — тот же, что у ванили, только после VMP: в конце {@code removeEntity}.
 *
 * <p>Поток: {@code removeEntity} игрока зовётся на главном потоке (выход — из {@code tickConnection}, возрождение и смена
 * измерения — из обработки пакетов и тика игрока) и под монитором {@code ChunkMap}, если стоит Async (он держит на
 * мониторе и {@code removeEntity}, и весь {@code ChunkMap.tick()} с фазой трекера rozb-threads). Фаза трекера на этот
 * момент не идёт, рабочие потоки режима {@code full} {@code removeEntity} не зовут (запрет этапа 1).
 */
public final class GhostViewers {
	private static final AtomicBoolean OFF_THREAD_WARNED = new AtomicBoolean();

	private GhostViewers() {
	}

	/** Снять {@code player} со всех трекеров; вернуть, сколько пар снято. */
	public static int drop(Collection<ChunkMap.TrackedEntity> trackers, ServerPlayer player) {
		ServerGamePacketListenerImpl conn = player.connection;
		if (conn == null) return 0; // у игрока без соединения пар нет; contains(null) у набора Async бросает NPE
		if (!player.level().getServer().isSameThread() && OFF_THREAD_WARNED.compareAndSet(false, true)) {
			// не ожидается (см. выше); не роняем, но сообщаем один раз — разбирать по стеку
			RozbThreads.LOG.warn("Исправление vmpGhostViewers: уход игрока из мира не на главном потоке (поток {})",
				Thread.currentThread().getName(), new IllegalStateException("стек вызова"));
		}
		int n = 0;
		// копия: removePlayer зовёт чужие обработчики (removePairing), карта трекеров при этом меняться не должна, но
		// у VMP она без замков — не рискуем ConcurrentModificationException посреди выхода игрока
		for (ChunkMap.TrackedEntity t : trackers.toArray(new ChunkMap.TrackedEntity[0])) {
			if (pw.rozb.mc.threads.tracker.TrackerRuntime.quarantined(t)) continue;
			if (((VmpFixTrackedAccess) t).rozbThreads$fixSeenBy().contains(conn)) {
				t.removePlayer(player);
				n++;
			}
		}
		VmpFixes.departed(n);
		return n;
	}
}
