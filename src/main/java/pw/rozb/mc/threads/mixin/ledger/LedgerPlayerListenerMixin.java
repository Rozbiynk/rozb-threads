package pw.rozb.mc.threads.mixin.ledger;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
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

/** Ранняя отсечка чёрного списка в {@code PlayerEventListener} до {@code ActionFactory} и NBT-сериализации. */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.listeners.PlayerEventListenerKt")
public abstract class LedgerPlayerListenerMixin {
	@Inject(method = "onBlockBreak(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedPlayerBreak(Level world, Player player, BlockPos pos,
			BlockState state, BlockEntity blockEntity, CallbackInfo ci) {
		if (LedgerOptim.skipBlockBreak(world, state, "player", player)) ci.cancel();
	}

	@Inject(method = "onItemPickUp(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/entity/player/Player;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedPickUp(ItemEntity entity, Player player, CallbackInfo ci) {
		if (entity != null && LedgerOptim.skipItemContainer("item-pick-up", entity.level(), entity.getItem(),
				"player", player)) {
			ci.cancel();
		}
	}

	@Inject(method = "onItemDrop(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/entity/LivingEntity;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedDrop(ItemEntity entity, LivingEntity playerOrGolem, CallbackInfo ci) {
		if (entity != null && LedgerOptim.skipItemDrop(entity.level(), entity.getItem(), playerOrGolem)) {
			ci.cancel();
		}
	}

	@Inject(method = "onEntityMount(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/player/Player;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedMount(Entity entity, Player player, CallbackInfo ci) {
		if (entity != null && LedgerOptim.skipEntity("entity-mount", entity.level(), entity, "player", player)) {
			ci.cancel();
		}
	}

	@Inject(method = "onEntityDismount(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/player/Player;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedDismount(Entity entity, Player player, CallbackInfo ci) {
		if (entity != null && LedgerOptim.skipEntity("entity-dismount", entity.level(), entity, "player", player)) {
			ci.cancel();
		}
	}
}
