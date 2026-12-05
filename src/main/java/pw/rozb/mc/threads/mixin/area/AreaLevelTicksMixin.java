package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Этап 2.2: запись отложенного тика из потока области. Сам тик ложится в контейнер чанка (под замком 3×3), а общий на
 * мир индекс «чанк → ближайший тик» обновляется под коротким листовым замком . Исполняет тики
 * главный поток вне фазы.
 */
@Mixin(LevelTicks.class)
public abstract class AreaLevelTicksMixin<T> {
	@Unique
	private final Object rozbThreads$indexLock = new Object();

	@WrapMethod(method = "updateContainerScheduling", require = 1)
	private void rozbThreads$lockIndex(ScheduledTick<T> nextTick, Operation<Void> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$indexLock) {
			original.call(nextTick);
		}
	}
}
