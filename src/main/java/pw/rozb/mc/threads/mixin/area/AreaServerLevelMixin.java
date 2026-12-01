package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaEntities;
import pw.rozb.mc.threads.area.AreaGate;

import java.util.function.Consumer;

/**
 * Этап 2.2: обход списка тика сущностей в {@code ServerLevel.tick} уходит в фазу областей ({@link AreaEntities}).
 * Обёртка поверх того, что стоит на этом вызове у других модов (Async заменяет его своим пулом): при включённом этапе
 * чужой обход не вызывается вовсе, при выключенном — всё как раньше.
 */
@Mixin(ServerLevel.class)
public abstract class AreaServerLevelMixin {
	@WrapOperation(method = "tick", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/entity/EntityTickList;forEach(Ljava/util/function/Consumer;)V"), require = 1)
	private void rozbThreads$entitiesByArea(EntityTickList list, Consumer<Entity> consumer, Operation<Void> original) {
		if (!AreaGate.entities()) {
			original.call(list, consumer);
			return;
		}
		AreaEntities.tick((ServerLevel) (Object) this, list, consumer, () -> original.call(list, consumer));
	}
}
