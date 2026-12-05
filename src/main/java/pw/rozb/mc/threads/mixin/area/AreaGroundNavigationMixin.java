package pw.rozb.mc.threads.mixin.area;

import com.google.common.collect.ImmutableSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: путь к далёкой цели . Наземная навигация перед поиском пути читает
 * чанк самой цели, чтобы опустить точку на землю. Цель моба может оказаться дальше замка 3×3 (игрок ушёл или
 * телепортировался, а цель ещё не сброшена) — тогда поток области этот чанк не читает: путь строится к исходной
 * точке, без поправки на землю. Сам поиск идёт только вокруг моба, в пределах замка.
 */
@Mixin(GroundPathNavigation.class)
public abstract class AreaGroundNavigationMixin extends PathNavigation {
	private AreaGroundNavigationMixin(Mob mob, Level level) {
		super(mob, level);
	}

	@Inject(method = "createPath(Lnet/minecraft/core/BlockPos;I)Lnet/minecraft/world/level/pathfinder/Path;",
		at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$farTarget(BlockPos pos, int reach, CallbackInfoReturnable<Path> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		int x = SectionPos.blockToSectionCoord(pos.getX());
		int z = SectionPos.blockToSectionCoord(pos.getZ());
		if (AreaGrid.owns(w.area(), x, z, AreaRuntime.areaSize())) return;
		cir.setReturnValue(createPath(ImmutableSet.of(pos), 8, false, reach));
	}
}
