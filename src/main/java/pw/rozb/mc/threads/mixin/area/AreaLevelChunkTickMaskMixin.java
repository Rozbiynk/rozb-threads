package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaTickMask;

/**
 * Битовая маска секций {@link LevelChunk}, которым нужны случайные тики ({@link AreaTickMask}).
 * Вычисляется лениво при первом случайном тике чанка и поддерживается актуальной при изменении блоков в
 * {@code setBlockState}: если бит секции не изменился (99,9 % правок блоков), {@code volatile}-запись не делается.
 */
@Mixin(LevelChunk.class)
public abstract class AreaLevelChunkTickMaskMixin extends ChunkAccess implements AreaTickMask {
	@Unique
	private volatile long rozbThreads$tickMask;

	private AreaLevelChunkTickMaskMixin() {
		super(null, null, null, null, 0L, null, null);
	}

	@Override
	public long rozbThreads$tickMask() {
		long m = rozbThreads$tickMask;
		return m != 0L ? m : rozbThreads$computeTickMask();
	}

	@Unique
	private long rozbThreads$computeTickMask() {
		LevelChunkSection[] secs = getSections();
		long calc = READY;
		int n = Math.min(secs.length, 63);
		for (int i = 0; i < n; i++) {
			if (secs[i].isRandomlyTicking()) calc |= 1L << i;
		}
		rozbThreads$tickMask = calc;
		return calc;
	}

	@Inject(method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
		at = @At("RETURN"), require = 1)
	private void rozbThreads$updateTickMask(BlockPos pos, BlockState state, int flags, CallbackInfoReturnable<BlockState> cir) {
		long m = rozbThreads$tickMask;
		if (m == 0L || cir.getReturnValue() == null) return;
		int idx = getSectionIndex(pos.getY());
		if (idx < 0 || idx >= 63) return;
		long bit = 1L << idx;
		if (getSection(idx).isRandomlyTicking()) {
			if ((m & bit) == 0L) rozbThreads$tickMask = m | bit;
		} else {
			if ((m & bit) != 0L) rozbThreads$tickMask = m & ~bit;
		}
	}

	@Inject(method = "replaceWithPacketData", at = @At("TAIL"), require = 1)
	private void rozbThreads$resetTickMask(CallbackInfo ci) {
		rozbThreads$tickMask = 0L;
	}
}
