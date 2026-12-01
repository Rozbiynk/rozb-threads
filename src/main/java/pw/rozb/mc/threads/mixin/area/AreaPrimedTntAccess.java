package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.item.PrimedTnt;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Этап 2.2: сила взрыва динамита (из NBT, 0…128) — для полосы у границы области в {@code AreaEntities}. */
@Mixin(PrimedTnt.class)
public interface AreaPrimedTntAccess {
	@Accessor("explosionPower")
	float rozbThreads$explosionPower();
}
