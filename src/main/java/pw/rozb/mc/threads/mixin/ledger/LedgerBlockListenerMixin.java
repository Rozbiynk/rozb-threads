package pw.rozb.mc.threads.mixin.ledger;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.ledger.LedgerOptim;

/** Ранняя отсечка чёрного списка в {@code BlockEventListener} до {@code ActionFactory} и сериализации BlockEntity. */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.listeners.BlockEventListenerKt")
public abstract class LedgerBlockListenerMixin {
	@Inject(method = "onBlockPlace(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;Ljava/lang/String;Lnet/minecraft/world/entity/player/Player;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedPlace(Level world, BlockPos pos, BlockState state, BlockEntity entity,
			String source, Player player, CallbackInfo ci) {
		if (LedgerOptim.skipBlockPlace(world, state, source, player)) ci.cancel();
	}

	@Inject(method = "onBlockBreak(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;Ljava/lang/String;Lnet/minecraft/world/entity/player/Player;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedBreak(Level world, BlockPos pos, BlockState state, BlockEntity entity,
			String source, Player player, CallbackInfo ci) {
		if (LedgerOptim.skipBlockBreak(world, state, source, player)) ci.cancel();
	}

	@Inject(method = "onBlockChange(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/level/block/entity/BlockEntity;Ljava/lang/String;Lnet/minecraft/world/entity/player/Player;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedChange(Level world, BlockPos pos, BlockState oldState, BlockState newState,
			BlockEntity oldBE, BlockEntity newBE, String source, Player player, CallbackInfo ci) {
		if (LedgerOptim.skipBlockChange(world, oldState, newState, source, player)) ci.cancel();
	}
}
