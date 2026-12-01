package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Этап 2.2, Lithium: набор «канонических» трекеров — обычный {@code ObjectOpenHashSet}, один на мир на каждый вид
 * трекеров (движение сущностей у воронок, изменения блоков). Воронка заводит трекеры в своём тике (главный поток), а
 * снимает при удалении блок-сущности: {@code BlockEntity.setRemoved} → {@code lithium$emitRemoved} →
 * {@code HopperBlockEntityMixin.invalidateCachedData} → {@code SectionedEntityMovementTracker.unRegister} →
 * {@code deleteCanonical}. Воронку ломает и поток области (взрыв крипера, иссушитель, кристалл Края) — два таких
 * взрыва в разных областях в одном тике пишут в набор одновременно. Оба метода — под листовым замком на самом наборе
 * (как у Async); внутри только хеш и сравнение трекеров, других замков и чтения чанков нет. Без Lithium миксин не
 * ставится.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.lithium.common.util.deduplication.LithiumInterner", remap = false)
public abstract class AreaLithiumInternerMixin {
	@WrapMethod(method = "getCanonical", require = 1)
	private Object rozbThreads$lockGet(Object value, Operation<Object> original) {
		synchronized (this) {
			return original.call(value);
		}
	}

	@WrapMethod(method = "deleteCanonical", require = 1)
	private void rozbThreads$lockDelete(Object value, Operation<Void> original) {
		synchronized (this) {
			original.call(value);
		}
	}
}
