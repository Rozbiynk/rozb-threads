package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.LodestoneTracker;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaNavigationGuard;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Проверка привязки компаса магнетита ({@code CompassItem.inventoryTick}): {@code LodestoneTracker.tick} обращается
 * к {@code PoiManager.existsAtPosition} по целевым координатам. Если цель в том же мире и в пределах границ мира, но
 * вне замка 3×3 потока области (например, компас в инвентаре медного голема), проверка переносится на главный поток
 * через барьер {@link AreaBarrier#world}.
 */
@Mixin(CompassItem.class)
public abstract class AreaLodestoneCompassMixin {
	@WrapMethod(method = "inventoryTick(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/EquipmentSlot;)V",
		require = 1)
	private void rozbThreads$farLodestone(ItemStack stack, ServerLevel level, Entity entity, @Nullable EquipmentSlot slot,
		Operation<Void> original) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) {
			original.call(stack, level, entity, slot);
			return;
		}
		LodestoneTracker tracker = stack.get(DataComponents.LODESTONE_TRACKER);
		if (tracker == null || !tracker.tracked() || tracker.target().isEmpty()) {
			original.call(stack, level, entity, slot);
			return;
		}
		GlobalPos gp = tracker.target().get();
		if (gp.dimension() != level.dimension()) {
			original.call(stack, level, entity, slot);
			return;
		}
		BlockPos pos = gp.pos();
		if (!level.isInWorldBounds(pos) || AreaNavigationGuard.canReadBlock(w.area(), pos.getX(), pos.getZ(), w.areaSize())) {
			original.call(stack, level, entity, slot);
			return;
		}
		AreaBarrier.world(() -> {
			if ((entity != null && entity.isRemoved()) || stack.isEmpty()) return;
			LodestoneTracker current = stack.get(DataComponents.LODESTONE_TRACKER);
			if (current != tracker) return;
			LodestoneTracker next = current.tick(level);
			if (next != current) {
				stack.set(DataComponents.LODESTONE_TRACKER, next);
			}
		});
	}
}
