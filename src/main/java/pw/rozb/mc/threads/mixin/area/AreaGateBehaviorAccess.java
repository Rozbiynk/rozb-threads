package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.ai.behavior.GateBehavior;
import net.minecraft.world.entity.ai.behavior.ShufflingList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Этап 2.2: поведения внутри составного ({@code GateBehavior}, {@code RunOne}) — для снимка перенесённой сущности. */
@Mixin(GateBehavior.class)
public interface AreaGateBehaviorAccess {
	@Accessor("behaviors")
	ShufflingList<?> rozbThreads$behaviors();
}
