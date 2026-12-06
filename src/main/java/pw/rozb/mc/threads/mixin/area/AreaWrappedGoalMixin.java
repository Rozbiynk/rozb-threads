package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import pw.rozb.mc.threads.area.AreaGoalFlags;

/**
 * Делегирует {@link AreaGoalFlags#rozbThreads$flagMask()} от {@link WrappedGoal} к внутренней {@link Goal},
 * минуя лишнее обращение к {@code EnumSet}.
 */
@Mixin(WrappedGoal.class)
public abstract class AreaWrappedGoalMixin implements AreaGoalFlags {
	@Shadow
	@Final
	private Goal goal;

	@Override
	public long rozbThreads$flagMask() {
		return ((AreaGoalFlags) goal).rozbThreads$flagMask();
	}
}
