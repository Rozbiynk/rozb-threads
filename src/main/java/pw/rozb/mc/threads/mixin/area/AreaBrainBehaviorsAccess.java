package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.schedule.Activity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;
import java.util.Set;

/**
 * Этап 2.2: все поведения мозга (идущие и стоящие) по приоритету и занятию — для перенесённой сущности
 * ({@code AreaMovedEntities}): поле стоящего поведения ваниль может прочитать при следующем запуске.
 */
@Mixin(Brain.class)
public interface AreaBrainBehaviorsAccess {
	@Accessor("availableBehaviorsByPriority")
	Map<Integer, Map<Activity, Set<BehaviorControl<?>>>> rozbThreads$behaviors();
}
