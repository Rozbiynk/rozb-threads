package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ambient.Bat;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Этап 2.2: точка, к которой летит летучая мышь, — для перенесённой сущности ({@code AreaMovedEntities}): мышь читает
 * блок в ней без проверки расстояния, пока не выберет новую (шанс 1/30 за тик).
 */
@Mixin(Bat.class)
public interface AreaBatAccess {
	@Accessor("targetPosition")
	@Nullable BlockPos rozbThreads$targetPosition();
}
