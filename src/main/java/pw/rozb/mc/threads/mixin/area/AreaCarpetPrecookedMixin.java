package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaPhase;

import java.util.Map;

/**
 * Этап 2.2, Carpet: правило {@code lagFreeSpawning} держит в мире карту «заготовок» мобов (по одной на тип): попытка
 * спавна берёт заготовку вместо создания моба, а при удачном спавне забирает её из карты и ставит в мир. Карта — обычный
 * {@code HashMap} на мир, и два потока областей получили бы одного и того же моба. Поток области получает свою карту
 * ({@link AreaPhase.Worker#precooked}), остальные потоки — карту мира, как у Carpet. Метод добавляет в {@code Level}
 * миксин Carpet, поэтому приоритет выше его; без Carpet миксин не ставится, нет метода (другая версия) — ничего не делает.
 */
@Mixin(value = Level.class, priority = 2000)
public abstract class AreaCarpetPrecookedMixin {
	@WrapMethod(method = "getPrecookedMobs", remap = false, require = 0)
	private Map<EntityType<?>, Entity> rozbThreads$precookedPerThread(Operation<Map<EntityType<?>, Entity>> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w) return w.precooked(this);
		return original.call();
	}
}
