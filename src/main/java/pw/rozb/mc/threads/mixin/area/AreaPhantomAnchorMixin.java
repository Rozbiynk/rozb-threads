package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: фантом, бросая атаку, поднимает точку привязки над рельефом — читает карту высот в её чанке. Точка привязки ставится над целью и может лежать дальше замка 3×3 области,
 * в которой тикает сам фантом (нарушение замка, замеченное на рабочем сервере). Если её чанк вне замка, чтение откладывается
 * главному потоку на барьер; случайная высота над рельефом берётся сразу, чтобы порядок случайных чисел фантома не
 * менялся. До барьера того же тика привязка остаётся прежней (над целью); если за это время её переставили — отложенная
 * запись не применяется.
 */
@Mixin(targets = "net.minecraft.world.entity.monster.Phantom$PhantomAttackStrategyGoal")
public abstract class AreaPhantomAnchorMixin {
	@Shadow
	@Final
	Phantom this$0;

	@Inject(method = "stop", at = @At("HEAD"), cancellable = true, require = 1)
	private void rozbThreads$deferAnchor(CallbackInfo ci) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		Phantom phantom = this$0;
		AreaPhantomAccess acc = (AreaPhantomAccess) phantom;
		BlockPos anchor = acc.rozbThreads$anchorPoint();
		if (anchor == null) return;
		int cx = SectionPos.blockToSectionCoord(anchor.getX()), cz = SectionPos.blockToSectionCoord(anchor.getZ());
		if (AreaGrid.owns(w.area(), cx, cz, AreaRuntime.areaSize())) return;
		int up = 10 + phantom.getRandom().nextInt(20);
		AreaBarrier.world(() -> {
			if (phantom.isRemoved() || acc.rozbThreads$anchorPoint() != anchor) return;
			acc.rozbThreads$anchorPoint(phantom.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, anchor).above(up));
		});
		ci.cancel();
	}
}
