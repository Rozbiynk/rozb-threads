package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestItemSensor;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaSensorSort;

import java.util.List;
import java.util.Optional;

/**
 * Быстрый поиск ближайшего желанного предмета в {@link NearestItemSensor}: один проход по списку сущностей вокруг
 * моба вместо ванильного двойного прохода (сортировка всего списка, затем линейный поиск первого подходящего).
 * Случай одного предмета обрабатывается без сортировки вовсе.
 */
@Mixin(value = NearestItemSensor.class, priority = 1100)
public abstract class AreaNearestItemSensorMixin {
	@WrapMethod(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Mob;)V", require = 1)
	private void rozbThreads$fastDoTick(ServerLevel level, Mob body, Operation<Void> original) {
		Brain<?> brain = body.getBrain();
		List<ItemEntity> list = level.getEntitiesOfClass(ItemEntity.class, body.getBoundingBox().inflate(32.0, 16.0, 32.0), item -> true);
		if (list.isEmpty()) {
			brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM, Optional.empty());
			return;
		}
		if (list.size() == 1) {
			ItemEntity item = list.get(0);
			boolean ok = body.wantsToPickUp(level, item.getItem()) && item.closerThan(body, 32.0) && body.hasLineOfSight(item);
			brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM, ok ? Optional.of(item) : Optional.empty());
			return;
		}
		Optional<ItemEntity> found = AreaSensorSort.selectNearest(list, body, (candidates, size) -> {
			for (int i = 0; i < size; i++) {
				ItemEntity item = (ItemEntity) candidates[i];
				if (body.wantsToPickUp(level, item.getItem()) && item.closerThan(body, 32.0) && body.hasLineOfSight(item)) {
					return Optional.of(item);
				}
			}
			return Optional.empty();
		});
		brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM, found);
	}
}