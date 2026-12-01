package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaExplosions;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: взрыв из потока области, который не помещается в замок 3×3 ({@link AreaExplosions}): сила из NBT или команды,
 * центр у дальнего края замка. Такой взрыв целиком исполняет главный поток на барьере того же тика — позже, чем в
 * ваниле (после остальных сущностей областей), но без чтения и записи за замком. Источник взрыва к этому времени может
 * быть уже удалён (крипер), ванильный взрыв это допускает: источник нужен только для урона и исключения из списка задетых.
 * Обычные взрывы идут как раньше, в потоке области.
 */
@Mixin(ServerLevel.class)
public abstract class AreaExplosionMixin {
	@WrapMethod(method = "explode", require = 1)
	private void rozbThreads$farToBarrier(@Nullable Entity source, @Nullable DamageSource damageSource,
			@Nullable ExplosionDamageCalculator damageCalculator, double x, double y, double z, float r, boolean fire,
			Level.ExplosionInteraction interaction, ParticleOptions small, ParticleOptions large,
			WeightedList<ExplosionParticleInfo> blockParticles, Holder<SoundEvent> sound, Operation<Void> original) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()
			|| AreaExplosions.fits(w.area(), x, z, r, AreaRuntime.areaSize())) {
			original.call(source, damageSource, damageCalculator, x, y, z, r, fire, interaction, small, large, blockParticles, sound);
			return;
		}
		AreaExplosions.deferred();
		AreaBarrier.world(() -> original.call(source, damageSource, damageCalculator, x, y, z, r, fire, interaction, small, large,
			blockParticles, sound));
	}
}
