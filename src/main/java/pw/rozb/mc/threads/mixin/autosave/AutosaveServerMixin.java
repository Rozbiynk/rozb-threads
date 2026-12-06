package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import pw.rozb.mc.threads.save.SpreadSave;

/**
 * : отличить плановое автосохранение от прочих. {@code autoSave} зовут два места {@code tickServer}: счётчик
 * раз в 5 минут и засыпание пустого сервера ({@code pause-when-empty-seconds}). После засыпания тиков нет — растянутый
 * проход не шёл бы, поэтому засыпание сохраняет по ванили: оно узнаётся по тому же условию, что в {@code tickServer}
 * ({@code emptyTicks} дошёл до порога). {@code /save-all} и остановка идут мимо {@code autoSave} — флага нет.
 *
 * <p>{@code @WrapMethod} оборачивает метод целиком и не мешает вставкам внутрь него (Carpet и Carpet TIS Addition
 * отмечают в {@code autoSave} начало и конец этапа для своих профилировщиков).
 */
@Mixin(MinecraftServer.class)
public abstract class AutosaveServerMixin implements SpreadSave.ServerHook {
	@Shadow
	private int emptyTicks;

	@Shadow
	protected abstract int pauseWhenEmptySeconds();

	@WrapMethod(method = "autoSave", require = 1)
	private void rozbThreads$markPlanned(Operation<Void> original) {
		int threshold = pauseWhenEmptySeconds() * 20;
		SpreadSave.beginAutoSave(!(threshold > 0 && emptyTicks >= threshold));
		try {
			original.call();
		} finally {
			SpreadSave.endAutoSave();
		}
	}
}
