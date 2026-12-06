package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.entity.EntityTickList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaEntities;
import pw.rozb.mc.threads.area.AreaGate;
import pw.rozb.mc.threads.area.AreaPhase;

import java.util.function.Consumer;

/**
 * Этап 2.2: обход списка тика сущностей в {@code ServerLevel.tick} уходит в фазу областей ({@link AreaEntities}).
 * Обёртка поверх того, что стоит на этом вызове у других модов (Async заменяет его своим пулом): при включённом этапе
 * чужой обход не вызывается вовсе, при выключенном — всё как раньше.
 *
 * <p>Также кэширует на поток области на время фазы (до точки безопасности или конца фазы) два частых чтения,
 * неизменных пока главный поток стоит на барьере: {@code getWorldBorder()} (иначе на каждый вызов лезет в
 * {@code SavedDataStorage.computeIfAbsent}) и {@code canSpawnEntitiesInChunk(ChunkPos)} (иначе на каждую попытку
 * спавна бьёт в карту видимости всех чанков мира).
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

	@WrapMethod(method = "getWorldBorder")
	private WorldBorder rozbThreads$cachedWorldBorder(Operation<WorldBorder> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
			Object cached = w.worldBorder(this);
			if (cached != null) return (WorldBorder) cached;
			WorldBorder wb = original.call();
			w.worldBorder(this, wb);
			return wb;
		}
		return original.call();
	}

	@WrapMethod(method = "canSpawnEntitiesInChunk")
	private boolean rozbThreads$cachedCanSpawn(ChunkPos pos, Operation<Boolean> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
			long key = pos.pack();
			int cached = w.spawnableGet(this, key);
			if (cached != 0) return cached > 0;
			boolean res = original.call(pos);
			w.spawnablePut(this, key, res);
			return res;
		}
		return original.call(pos);
	}
}
