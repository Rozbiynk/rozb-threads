package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: общие на мир структуры POI, в которые пишет каждый {@code take} и {@code release} жителя: набор изменённых
 * чанков и трекер расстояний до деревни . Запись в них и чтение расстояния
 * — под одним листовым замком. Пересчёт трекера ({@code runAllUpdates}) обходит секции далеко вокруг, поэтому из потока
 * области он не запускается: расстояние читается как есть, пересчитывает главный поток в {@code PoiManager.tick}
 * (отставание — не больше тика).
 */
@Mixin(PoiManager.class)
public abstract class AreaPoiManagerMixin {
	@Unique
	private final Object rozbThreads$poiLock = new Object();

	@WrapMethod(method = "setDirty", require = 1)
	private void rozbThreads$lockDirty(long sectionPos, Operation<Void> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$poiLock) {
			original.call(sectionPos);
		}
	}

	@WrapMethod(method = "onSectionLoad", require = 1)
	private void rozbThreads$lockLoad(long sectionPos, Operation<Void> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$poiLock) {
			original.call(sectionPos);
		}
	}

	@WrapMethod(method = "sectionsToVillage", require = 1)
	private int rozbThreads$lockDistance(SectionPos sectionPos, Operation<Integer> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$poiLock) {
			return original.call(sectionPos);
		}
	}

	@WrapOperation(method = "sectionsToVillage", require = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/ai/village/poi/PoiManager$DistanceTracker;runAllUpdates()V"))
	private void rozbThreads$noUpdatesInArea(PoiManager.DistanceTracker tracker, Operation<Void> original) {
		if (!AreaBarrier.worker()) original.call(tracker);
	}
}
