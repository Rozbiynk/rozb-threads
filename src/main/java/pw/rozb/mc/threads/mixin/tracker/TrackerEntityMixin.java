package pw.rozb.mc.threads.mixin.tracker;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.tracker.TrackerSlot;

import java.util.Set;

/**
 * Этап 1: доступ фазы трекера к закрытым полям {@code TrackedEntity} и номер трекера в массивах фазы. Поведение
 * трекера не меняет. Тип {@code seenBy} на сервере задаёт победитель Async и Lithium (оба подменяют инициализатор) —
 * дескриптор поля всё равно {@code Set}, а реальный класс фаза пишет в лог и сводку при первом тике.
 */
@Mixin(ChunkMap.TrackedEntity.class)
public abstract class TrackerEntityMixin implements TrackerSlot {
	@Shadow
	@Final
	private Entity entity;
	@Shadow
	@Final
	private Set<ServerPlayerConnection> seenBy;
	@Shadow
	@Final
	private ServerEntity serverEntity;

	@Unique
	private int rozbThreads$epoch;
	@Unique
	private int rozbThreads$slot = -1;

	@Override
	public Entity rozbThreads$entity() {
		return entity;
	}

	@Override
	public Set<ServerPlayerConnection> rozbThreads$seenBy() {
		return seenBy;
	}

	@Override
	public ServerEntity rozbThreads$serverEntity() {
		return serverEntity;
	}

	@Override
	public int rozbThreads$slot(int epoch) {
		return rozbThreads$epoch == epoch ? rozbThreads$slot : -1;
	}

	@Override
	public void rozbThreads$slot(int epoch, int slot) {
		rozbThreads$epoch = epoch;
		rozbThreads$slot = slot;
	}
}
