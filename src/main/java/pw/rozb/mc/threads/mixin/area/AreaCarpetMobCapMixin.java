package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.LocalMobCapCalculator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaSpawn;

/**
 * Этап 2.2, Carpet: предел категории в лимите мобов на игрока. Carpet вставлен в начало
 * {@code MobCategory.getMaxInstancesPerChunk} и на каждый вызов считает {@code max * Math.pow(2, mobcap_exponent / 4)}
 * (перед ним ещё проверка ServerCore), а {@code MobCounts.canSpawn} зовёт метод на каждого игрока у каждого чанка спавна
 * по каждой категории. Поток области берёт значение из снимка, который главный поток снял перед фазой настоящим
 * методом ({@link AreaSpawn#begin}): правило, настройки ServerCore и его динамический предел меняет только главный
 * поток, а он в фазе работает лишь в точке безопасности, после которой снимок снимается заново.
 *
 * <p>Тело метода у VMP своё ({@code @Overwrite} из миксина с приоритетом 1050), вызов в нём тот же. Вставлять в метод,
 * влитый миксином с приоритетом выше своего, Mixin отказывается и снимает весь класс миксина с предупреждением
 * «cannot inject into … merged by …» — поэтому приоритет здесь выше, чем у VMP. Только с Carpet (без него метод и так
 * дешёвый); не нашёлся вызов — {@code require = 0}, значение считается как раньше.
 */
@Mixin(value = LocalMobCapCalculator.MobCounts.class, priority = 1100)
public abstract class AreaCarpetMobCapMixin {
	@WrapOperation(method = "canSpawn", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/MobCategory;getMaxInstancesPerChunk()I"))
	private int rozbThreads$capFromSnapshot(MobCategory category, Operation<Integer> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
			int[] caps = AreaSpawn.caps();
			if (caps != null) return caps[category.ordinal()];
		}
		return original.call(category);
	}
}
