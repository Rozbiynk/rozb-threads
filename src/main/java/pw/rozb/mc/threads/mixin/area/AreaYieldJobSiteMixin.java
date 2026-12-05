package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.ai.behavior.YieldJobSite;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: безработный житель с будущим рабочим местом ({@code POTENTIAL_JOB_SITE}) каждый тик читает тип POI по
 * позиции из памяти — без проверки расстояния . С тех пор как вагонетки и лодки
 * тикают в областях, житель-пассажир может увезти память о застолблённом верстаке за пределы замка 3×3. Тогда поток
 * области отвечает «POI нет»: ваниль на пустой ответ сразу возвращает {@code true} и ничего не делает — житель в этот
 * тик не уступает место соседу. Уступить он может только соседу из {@code NEAREST_LIVING_ENTITIES}, то есть рядом с
 * собой, а рабочее место далеко — к нему он ещё не дошёл.
 */
@Mixin(YieldJobSite.class)
public abstract class AreaYieldJobSiteMixin {
	@WrapOperation(method = "lambda$create$2", require = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/ai/village/poi/PoiManager;getType(Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;"))
	private static Optional<Holder<PoiType>> rozbThreads$farPotentialJobSite(PoiManager poi, BlockPos pos,
		Operation<Optional<Holder<PoiType>>> original) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork() || AreaGrid.owns(w.area(),
			SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()), AreaRuntime.areaSize())) {
			return original.call(poi, pos);
		}
		return Optional.empty();
	}
}
