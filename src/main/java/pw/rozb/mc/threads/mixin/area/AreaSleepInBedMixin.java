package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.SleepInBed;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: житель перед сном читает блок кровати из памяти раньше, чем проверяет, что стоит рядом с ней (
 * «Дальность и нарушения»). Кровать может быть где угодно в мире — жителя увели или увезли. Если её чанк вне замка 3×3
 * области, вместо чтения подставляется воздух: результат тот же, что в ванили, потому что до кровати дальше двух блоков
 * и условие ложно при любом блоке.
 */
@Mixin(SleepInBed.class)
public abstract class AreaSleepInBedMixin {
	@WrapOperation(method = "checkExtraStartConditions", require = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/server/level/ServerLevel;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
	private BlockState rozbThreads$farBed(ServerLevel level, BlockPos pos, Operation<BlockState> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork() && !AreaGrid.owns(w.area(),
			SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()), AreaRuntime.areaSize())) {
			return Blocks.AIR.defaultBlockState();
		}
		return original.call(level, pos);
	}
}
