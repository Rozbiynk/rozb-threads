package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaBarrier;

/**
 * Этап 2.2: шалкер в потоке области (шаг 2). Открываясь, он сдвигает соседей в своей коробке
 * ({@code Shulker.onPeekAmountChange} → {@code entity.move(MoverType.SHULKER, …)}). Сдвиг игрока (и бота Carpet) —
 * запись позиции игрока: {@code ServerWaypointManager}, раскладка игроков для спавна , — поэтому
 * он уходит на барьер того же тика, до тика самого игрока. Остальных соседей шалкер двигает сам, как моб толкает моба:
 * они в его замке, сдвиг меньше блока.
 */
@Mixin(Shulker.class)
public abstract class AreaShulkerPushMixin {
	@WrapOperation(method = "onPeekAmountChange", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"),
		require = 1)
	private void rozbThreads$pushPlayerOnBarrier(Entity entity, MoverType type, Vec3 delta, Operation<Void> original) {
		if (!(entity instanceof ServerPlayer) || !AreaBarrier.worker()) {
			original.call(entity, type, delta);
			return;
		}
		AreaBarrier.world(() -> {
			if (!entity.isRemoved()) entity.move(type, delta);
		});
	}
}
