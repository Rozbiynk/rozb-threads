package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Этап 2.2: цели выбора цели моба — для снимка перенесённой сущности ({@code AreaMovedEntities}). */
@Mixin(Mob.class)
public interface AreaMobGoalsAccess {
	@Accessor("targetSelector")
	GoalSelector rozbThreads$targetSelector();
}
