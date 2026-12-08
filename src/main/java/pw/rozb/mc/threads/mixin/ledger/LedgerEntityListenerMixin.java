package pw.rozb.mc.threads.mixin.ledger;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.ledger.LedgerOptim;

/** Ранняя отсечка чёрного списка в {@code EntityCallbackListener} до {@code entity.createNbt()}. */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.listeners.EntityCallbackListenerKt")
public abstract class LedgerEntityListenerMixin {
	@Inject(method = "onKill(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedKillSource(Level world, BlockPos pos, Entity entity,
			DamageSource source, CallbackInfo ci) {
		if (LedgerOptim.skipEntityKill(world, entity, source)) ci.cancel();
	}

	@Inject(method = "onKill(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;Ljava/lang/String;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedKillNamed(Level world, BlockPos pos, Entity entity,
			String source, CallbackInfo ci) {
		if (LedgerOptim.skipEntityKill(world, entity, source)) ci.cancel();
	}

	@Inject(method = "onModify(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/Entity;Ljava/lang/String;)V",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private static void rozbThreads$skipBlacklistedModify(Level world, BlockPos pos, CompoundTag oldEntityTags,
			Entity entity, ItemStack itemStack, Entity entityActor, String sourceType, CallbackInfo ci) {
		if (LedgerOptim.skipEntity("entity-change", world, entity, sourceType, entityActor)) ci.cancel();
	}
}
