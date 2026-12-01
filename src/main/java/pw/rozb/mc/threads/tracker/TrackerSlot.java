package pw.rozb.mc.threads.tracker;

import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;

import java.util.Set;

/**
 * Что фаза трекера берёт у {@code ChunkMap.TrackedEntity} (миксин {@code TrackerEntityMixin}): закрытые поля и номер
 * трекера в массивах текущей фазы. Номер действует только в своей фазе ({@code epoch}): у трекера из прошлой фазы или
 * у снятого из VMP номера нет ({@code -1}).
 */
public interface TrackerSlot {
	Entity rozbThreads$entity();

	Set<ServerPlayerConnection> rozbThreads$seenBy();

	ServerEntity rozbThreads$serverEntity();

	/** Номер в фазе {@code epoch} или {@code -1}. Пишет главный поток до раздачи шага, читают рабочие. */
	int rozbThreads$slot(int epoch);

	void rozbThreads$slot(int epoch, int slot);
}
