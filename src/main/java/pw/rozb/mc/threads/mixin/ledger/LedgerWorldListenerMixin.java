package pw.rozb.mc.threads.mixin.ledger;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.ledger.LedgerOptim;

/** Ранняя отсечка чёрного списка в {@code WorldEventListener} (вставка и извлечение предметов). */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.listeners.WorldEventListenerKt")
public abstract class LedgerWorldListenerMixin {
	@Inject(method = "onItemRemove(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/BlockPos;Lnet/minecraft/server/level/ServerLevel;Ljava/lang/String;Lnet/minecraft/world/entity/LivingEntity;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedRemove(ItemStack stack, BlockPos pos, ServerLevel world,
			String source, LivingEntity entity, CallbackInfo ci) {
		if (LedgerOptim.skipItemContainer("item-remove", world, stack, source, entity)) ci.cancel();
	}

	@Inject(method = "onItemInsert(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/BlockPos;Lnet/minecraft/server/level/ServerLevel;Ljava/lang/String;Lnet/minecraft/world/entity/LivingEntity;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedInsert(ItemStack stack, BlockPos pos, ServerLevel world,
			String source, LivingEntity entity, CallbackInfo ci) {
		if (LedgerOptim.skipItemContainer("item-insert", world, stack, source, entity)) ci.cancel();
	}
}
