package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Этап 2.2: счётчик порядка отложенных тиков мира ({@code Level.nextSubTickCount}, обычный {@code long ++}). Его
 * берёт каждый {@code scheduleTick}, а отложенные тики ставят и потоки областей (нажимная плита и детекторный рельс
 * под сущностью, наблюдатель и повторитель на соседском обновлении от неё). Без замка два потока могли прочитать одно
 * значение, а запоздавшая запись — откатить счётчик назад: следующий тик того же потока получил бы номер меньше
 * предыдущего, и два тика на одну игровую отметку с одним приоритетом исполнились бы в обратном порядке. Листовой
 * замок: внутри ничего не берётся. Порядок между потоками разных областей остаётся порядком прихода — их замки 3×3 не
 * пересекаются, механизмы друг друга не видят.
 */
@Mixin(Level.class)
public abstract class AreaSubTickMixin {
	@Unique
	private final Object rozbThreads$subTickLock = new Object();

	@WrapMethod(method = "nextSubTickCount", require = 1)
	private long rozbThreads$ordered(Operation<Long> original) {
		synchronized (rozbThreads$subTickLock) {
			return original.call();
		}
	}
}
