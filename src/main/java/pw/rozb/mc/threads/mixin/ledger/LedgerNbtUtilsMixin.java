package pw.rozb.mc.threads.mixin.ledger;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.ledger.LedgerOptim;

/** Кэш свойств состояний блоков для {@code Ledger.NbtUtils.blockStateToProperties}. */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.utility.NbtUtils")
public abstract class LedgerNbtUtilsMixin {
	@Inject(method = "blockStateToProperties(Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/nbt/CompoundTag;",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void rozbThreads$fastBlockStateProperties(BlockState state, CallbackInfoReturnable<CompoundTag> cir) {
		if (LedgerOptim.active()) {
			cir.setReturnValue(LedgerOptim.blockStateProperties(state));
		}
	}
}
