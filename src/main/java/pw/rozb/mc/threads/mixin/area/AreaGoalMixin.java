package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.ai.goal.Goal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaGoalFlags;

import java.util.EnumSet;

/**
 * Кэш битовой маски {@link Goal.Flag} на самой цели ({@link AreaGoalFlags}, идея Paper 0018).
 * Обновляется в {@code setFlags}; если подкласс переопределил {@code getFlags()} и вернул другое множество,
 * автоматически пересчитывается по нему.
 */
@Mixin(Goal.class)
public abstract class AreaGoalMixin implements AreaGoalFlags {
	@Shadow
	@Final
	private EnumSet<Goal.Flag> flags;

	@Shadow
	public abstract EnumSet<Goal.Flag> getFlags();

	@Unique
	private long rozbThreads$flagMask;

	@Inject(method = "setFlags", at = @At("TAIL"), require = 1)
	private void rozbThreads$updateFlagMask(EnumSet<Goal.Flag> newFlags, CallbackInfo ci) {
		long m = 0L;
		for (Goal.Flag f : flags) m |= 1L << f.ordinal();
		rozbThreads$flagMask = m;
	}

	@Override
	public long rozbThreads$flagMask() {
		EnumSet<Goal.Flag> actual = getFlags();
		if (actual == flags) return rozbThreads$flagMask;
		long m = 0L;
		for (Goal.Flag f : actual) m |= 1L << f.ordinal();
		return m;
	}
}
