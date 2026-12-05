package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.Level;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Этап 2.2: {@code Level.randValue} на поток . Поле — состояние генератора случайных
 * позиций в чанке ({@code getBlockRandomPos}: молния, снег и лёд, случайные тики); потоки областей писали в одно поле.
 * Поток области читает и пишет свою ячейку ({@link AreaPhase.Worker#rand}), остальные потоки — поле мира, как в ваниле.
 * Отдельно от {@code AreaLevelRandomMixin} и без {@code require}: не встанет (метод переписан чужим модом) — останется
 * прежняя безвредная гонка, а обёртка {@code Level.random} не пострадает.
 */
@Mixin(Level.class)
public abstract class AreaLevelRandValueMixin {
	@WrapOperation(method = "getBlockRandomPos", at = @At(value = "FIELD",
		target = "Lnet/minecraft/world/level/Level;randValue:I", opcode = Opcodes.GETFIELD))
	private int rozbThreads$randValueRead(Level level, Operation<Integer> original) {
		return Thread.currentThread() instanceof AreaPhase.Worker w ? w.rand : original.call(level);
	}

	@WrapOperation(method = "getBlockRandomPos", at = @At(value = "FIELD",
		target = "Lnet/minecraft/world/level/Level;randValue:I", opcode = Opcodes.PUTFIELD))
	private void rozbThreads$randValueWrite(Level level, int value, Operation<Void> original) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w) w.rand = value;
		else original.call(level, value);
	}
}
