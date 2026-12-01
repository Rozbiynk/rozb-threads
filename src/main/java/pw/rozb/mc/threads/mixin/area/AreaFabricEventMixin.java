package pw.rozb.mc.threads.mixin.area;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import pw.rozb.mc.threads.area.AreaHandlers;

/**
 * Этап 2.2: слушатели событий Fabric API непомеченных модов — под общим замком обработчиков.
 * Подмена — при регистрации: событие получает обёртку того же интерфейса ({@link AreaHandlers}).
 */
@Mixin(targets = "net.fabricmc.fabric.impl.base.event.ArrayBackedEvent")
public abstract class AreaFabricEventMixin {
	@Shadow(remap = false)
	private Object[] handlers;

	@ModifyVariable(method = "register(Lnet/minecraft/resources/Identifier;Ljava/lang/Object;)V", at = @At("HEAD"), argsOnly = true,
		ordinal = 0, require = 1, remap = false)
	private Object rozbThreads$wrapListener(Object listener) {
		return AreaHandlers.wrap(handlers.getClass().getComponentType(), listener);
	}
}
