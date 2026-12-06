package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaGoalFlags;

import java.util.EnumSet;
import java.util.Map;

/**
 * Ускорение {@link GoalSelector#tick()} через битовую маску флагов {@link Goal.Flag} (идея Paper 0018):
 * заменяет обход {@code EnumSet.iterator()} в {@code goalContainsAnyFlags} (1 битовое AND) и
 * {@code goalCanBeReplacedForAllFlags} (цикл по установленным битам {@code long}, 0 аллокаций).
 * Ванильные {@code disabledFlags} и {@code lockedFlags} остаются полностью актуальными.
 */
@Mixin(GoalSelector.class)
public abstract class AreaGoalSelectorMixin {
	@Shadow
	@Final
	private static WrappedGoal NO_GOAL;

	@Unique
	private static final Goal.Flag[] ROZB_FLAGS = Goal.Flag.values();

	@Unique
	private long rozbThreads$disabledMask;

	@Inject(method = "disableControlFlag", at = @At("TAIL"), require = 1)
	private void rozbThreads$disableFlagMask(Goal.Flag flag, CallbackInfo ci) {
		rozbThreads$disabledMask |= 1L << flag.ordinal();
	}

	@Inject(method = "enableControlFlag", at = @At("TAIL"), require = 1)
	private void rozbThreads$enableFlagMask(Goal.Flag flag, CallbackInfo ci) {
		rozbThreads$disabledMask &= ~(1L << flag.ordinal());
	}

	@Redirect(method = "tick",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/entity/ai/goal/GoalSelector;goalContainsAnyFlags(Lnet/minecraft/world/entity/ai/goal/WrappedGoal;Ljava/util/EnumSet;)Z"),
		require = 0)
	private boolean rozbThreads$fastContainsAnyFlags(WrappedGoal goal, EnumSet<Goal.Flag> disabled) {
		return (((AreaGoalFlags) goal).rozbThreads$flagMask() & rozbThreads$disabledMask) != 0L;
	}

	@Redirect(method = "tick",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/entity/ai/goal/GoalSelector;goalCanBeReplacedForAllFlags(Lnet/minecraft/world/entity/ai/goal/WrappedGoal;Ljava/util/Map;)Z"),
		require = 0)
	private boolean rozbThreads$fastCanBeReplaced(WrappedGoal goal, Map<Goal.Flag, WrappedGoal> locked) {
		long m = ((AreaGoalFlags) goal).rozbThreads$flagMask();
		while (m != 0L) {
			Goal.Flag flag = ROZB_FLAGS[Long.numberOfTrailingZeros(m)];
			m &= m - 1L;
			if (!locked.getOrDefault(flag, NO_GOAL).canBeReplacedBy(goal)) return false;
		}
		return true;
	}
}
