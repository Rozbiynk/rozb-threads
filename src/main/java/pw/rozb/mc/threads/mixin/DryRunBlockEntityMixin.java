package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import pw.rozb.mc.threads.dryrun.DryRun;
import pw.rozb.mc.threads.dryrun.DryRunCategory;
import pw.rozb.mc.threads.dryrun.DryRunPoint;
import pw.rozb.mc.threads.dryrun.DryRunRecorder;
import pw.rozb.mc.threads.dryrun.DryRunWorld;

/**
 * Сухой прогон: тикер одной блок-сущности. Обёрнут {@code LevelChunk$BoundTickingBlockEntity.tick} целиком, а не вызов
 * в {@code Level.tickBlockEntities}: цикл тикеров переписывает Lithium (усыпление, {@code chunk_tickable}), а сюда
 * попадает каждый настоящий тик блок-сущности. Усыплённые Lithium тикеры сюда не доходят — их цена ноль и в замере.
 */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public abstract class DryRunBlockEntityMixin {
	@Shadow
	@Final
	private BlockEntity blockEntity;

	@WrapMethod(method = "tick()V", require = 0)
	private void rozbThreads$dryRunBlockEntity(Operation<Void> original) {
		DryRunRecorder r = DryRun.REC;
		if (!r.on || !(blockEntity.getLevel() instanceof DryRunWorld dw)) {
			original.call();
			return;
		}
		BlockPos pos = blockEntity.getBlockPos();
		DryRunRecorder.Frames f = r.enter(dw.rozbThreads$dryRunWorld(), DryRunCategory.BLOCK_ENTITY.ordinal(),
			pos.getX() >> 4, pos.getZ() >> 4, DryRunPoint.BLOCK_ENTITY);
		try {
			original.call();
		} finally {
			f.exit();
		}
	}
}
