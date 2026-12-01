package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Этап 2.2: концы перемещения сущности за тик ({@code Entity.Movement}, закрытая запись) — для {@code AreaEntityMovedState}. */
@Mixin(targets = "net.minecraft.world.entity.Entity$Movement")
public interface AreaEntityMovementAccess {
	@Accessor("from")
	Vec3 rozbThreads$from();

	@Accessor("to")
	Vec3 rozbThreads$to();
}
