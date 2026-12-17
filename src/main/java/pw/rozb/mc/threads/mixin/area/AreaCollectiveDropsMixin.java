package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.CollectiveDropCapture;

import java.util.List;

/**
 * Совместимость с Collective: переносит захват дропа смерти моба ({@code CollectiveFabricEvents}) с общих статических
 * непотокобезопасных структур ({@code ArrayDeque} + {@code WeakHashMap<..., ArrayList>}) на {@link CollectiveDropCapture}
 * ({@code ThreadLocal} на поток). Без Collective молча пропускается ({@code @Pseudo}).
 */
@Pseudo
@Mixin(targets = "com.natamus.collective.fabric.events.CollectiveFabricEvents", remap = false)
public abstract class AreaCollectiveDropsMixin {
	@Inject(method = "onLivingEntityStartsDroppingLoot(Lnet/minecraft/world/entity/LivingEntity;)V",
		at = @At("HEAD"), cancellable = true, require = 0)
	private static void rozbThreads$startDroppingLoot(LivingEntity entity, CallbackInfo ci) {
		CollectiveDropCapture.start(entity);
		ci.cancel();
	}

	@Inject(method = "onLivingEntityStopsDroppingLoot(Lnet/minecraft/world/entity/LivingEntity;)Ljava/util/List;",
		at = @At("HEAD"), cancellable = true, require = 0)
	private static void rozbThreads$stopDroppingLoot(LivingEntity entity, CallbackInfoReturnable<List<ItemEntity>> cir) {
		cir.setReturnValue(CollectiveDropCapture.stop(entity));
	}

	@Inject(method = "onEntityAddedToLevel(Lnet/minecraft/world/entity/Entity;)V",
		at = @At("HEAD"), cancellable = true, require = 0)
	private static void rozbThreads$entityAddedToLevel(Entity entity, CallbackInfo ci) {
		if (entity instanceof ItemEntity item) CollectiveDropCapture.recordItem(item);
		ci.cancel();
	}
}
