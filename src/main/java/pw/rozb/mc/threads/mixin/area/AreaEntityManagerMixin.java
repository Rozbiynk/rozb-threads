package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Этап 2.2: набор известных UUID сущностей мира — его меняют спавн и смерть в потоках разных областей. */
@Mixin(PersistentEntitySectionManager.class)
public abstract class AreaEntityManagerMixin<T extends EntityAccess> {
	@Shadow
	@Final
	@Mutable
	private Set<UUID> knownUuids;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrent(CallbackInfo ci) {
		Set<UUID> set = ConcurrentHashMap.newKeySet();
		set.addAll(knownUuids);
		knownUuids = set;
	}
}
