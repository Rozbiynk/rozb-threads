package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaPhase;

/**
 * Проверка потока в {@code Level.getBlockEntity} : вне потока мира ваниль молча отдаёт
 * {@code null}. Поток области под своим замком 3×3 считается потоком мира. Обёртка, а не редирект: тот же вызов уже
 * перехватывает Async для своего пула.
 */
@Mixin(Level.class)
public abstract class AreaLevelMixin {
	@Shadow
	@Final
	private Thread thread;

	@WrapOperation(method = "getBlockEntity", at = @At(value = "INVOKE", target = "Ljava/lang/Thread;currentThread()Ljava/lang/Thread;"),
		require = 1)
	private Thread rozbThreads$areaIsLevelThread(Operation<Thread> original) {
		Thread t = original.call();
		return t instanceof AreaPhase.Worker w && w.inWork() ? thread : t;
	}
}
