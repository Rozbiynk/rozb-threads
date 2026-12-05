package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

import java.util.Optional;
import java.util.function.BiPredicate;

/**
 * Этап 2.2: житель отказывается от POI . Кровать или рабочее место в памяти
 * жителя могут быть где угодно — за сотни блоков и даже в другом мире (жителя увезли). Отказ от POI вне замка 3×3
 * исполняет главный поток на барьере: позиция берётся из памяти сразу (вызвавший код её тут же стирает).
 */
@Mixin(Villager.class)
public abstract class AreaVillagerPoiMixin {
	@WrapMethod(method = "releasePoi", require = 1)
	private void rozbThreads$farRelease(MemoryModuleType<GlobalPos> memoryType, Operation<Void> original) {
		Villager self = (Villager) (Object) this;
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork() || !(self.level() instanceof ServerLevel level)) {
			original.call(memoryType);
			return;
		}
		Optional<GlobalPos> memory = self.getBrain().getMemory(memoryType);
		if (memory.isEmpty()) return;
		GlobalPos at = memory.get();
		if (at.dimension() == level.dimension() && AreaGrid.owns(w.area(), SectionPos.blockToSectionCoord(at.pos().getX()),
			SectionPos.blockToSectionCoord(at.pos().getZ()), AreaRuntime.areaSize())) {
			original.call(memoryType);
			return;
		}
		AreaBarrier.world(() -> {
			// то же, что делает ванильный releasePoi, но по позиции, взятой из памяти до её стирания
			ServerLevel poiLevel = level.getServer().getLevel(at.dimension());
			if (poiLevel == null) return;
			PoiManager poi = poiLevel.getPoiManager();
			Optional<Holder<PoiType>> type = poi.getType(at.pos());
			BiPredicate<Villager, Holder<PoiType>> fits = Villager.POI_MEMORIES.get(memoryType);
			if (type.isPresent() && fits != null && fits.test(self, type.get())) {
				poi.release(at.pos());
				poiLevel.debugSynchronizers().updatePoi(at.pos());
			}
		});
	}
}
