package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.NearestVisibleLivingEntities;
import net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaSensorSort;

import java.util.List;

/**
 * Быстрый отбор ближайших живых сущностей в {@link NearestLivingEntitySensor}: сортировка по расстоянию до цели
 * ({@link AreaSensorSort}) вместо ванильного создания списка с буфером и последующего фильтра, а память мозга
 * заполняется одним проходом.
 */
@Mixin(value = NearestLivingEntitySensor.class, priority = 1100)
public abstract class AreaNearestLivingEntitySensorMixin<T extends LivingEntity> {
	@WrapMethod(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", require = 1)
	private void rozbThreads$fastDoTick(ServerLevel level, T body, Operation<Void> original) {
		double followRange = body.getAttributeValue(Attributes.FOLLOW_RANGE);
		AABB aabb = body.getBoundingBox().inflate(followRange, followRange, followRange);
		List<LivingEntity> list = level.getEntitiesOfClass(LivingEntity.class, aabb, e -> e != body && e.isAlive());
		if (list.size() > 1) AreaSensorSort.sortInPlace(list, body);
		Brain<?> brain = body.getBrain();
		brain.setMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES, list);
		brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_LIVING_ENTITIES, new NearestVisibleLivingEntities(level, body, list));
	}
}