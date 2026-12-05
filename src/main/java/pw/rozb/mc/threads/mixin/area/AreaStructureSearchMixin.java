package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: поиск ближайшей структуры из потока области (п. 5). Поиск идёт на десятки чанков
 * от точки, читает и догружает чанки до стартов структур — за замком 3×3. Из сущностей областей его зовёт дельфин
 * ({@code DolphinSwimToTreasureGoal.start}, 50 чанков); карта исследователя закрыта целиком в
 * {@link AreaExplorationMapMixin}. Из потока области поиск исполняет главный поток в точке безопасности.
 */
@Mixin(ServerLevel.class)
public abstract class AreaStructureSearchMixin {
	@WrapMethod(method = "findNearestMapStructure", require = 1)
	private BlockPos rozbThreads$atSafepoint(TagKey<Structure> tag, BlockPos origin, int maxSearchRadius, boolean createReference,
			Operation<BlockPos> original) {
		if (AreaPhase.currentWorker() == null) return original.call(tag, origin, maxSearchRadius, createReference);
		return AreaRuntime.onMain(() -> original.call(tag, origin, maxSearchRadius, createReference));
	}
}
