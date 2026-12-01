package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Этап 2.2, Lithium: {@code Level.randValue} на поток в его случайных тиках. Опция Lithium
 * {@code world.chunk_ticking.random_block_ticking} добавляет в {@code ServerLevel} свой метод
 * {@code getRandomBlockIndexForRandomTick}: тот же шаг генератора по тому же полю, что в {@code getBlockRandomPos}, но
 * ответ — номер блока в секции. Для потока области шаг делается по его ячейке ({@link AreaPhase.Worker#rand}) той же
 * формулой (Lithium 0.25.3, в 0.26.4 та же), остальные потоки идут в метод Lithium. Приоритет выше, чем у миксина Lithium: иначе в его
 * метод вставить нельзя. Без Lithium миксин не ставится; нет метода (опция выключена, другая версия) — ничего не делает.
 */
@Mixin(value = ServerLevel.class, priority = 2000)
public abstract class AreaLithiumRandomTickMixin {
	@WrapMethod(method = "getRandomBlockIndexForRandomTick", remap = false, require = 0)
	private int rozbThreads$randomTickIndexPerThread(Operation<Integer> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w) {
			w.rand = w.rand * 3 + 1013904223;
			int r = w.rand >> 2;
			return r & 15 | r >> 8 & 3840 | r >> 4 & 240;
		}
		return original.call();
	}
}
