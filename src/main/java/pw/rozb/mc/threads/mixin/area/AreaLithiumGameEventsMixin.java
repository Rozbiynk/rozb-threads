package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.world.level.gameevent.GameEventListenerRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/**
 * Этап 2.2, Lithium: хранилище слушателей игровых событий — карта на мир. Читает её каждое игровое событие из потоков
 * областей, меняет регистрация первого слушателя в чанке (в том числе блоком, поставленным из области). Все четыре
 * метода — под одним листовым замком (как у Async). Без Lithium миксин не ставится.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.lithium.common.world.GameEventDispatcherStorage", remap = false)
public abstract class AreaLithiumGameEventsMixin {
	@WrapMethod(method = "addChunk", require = 1)
	private void rozbThreads$lockAdd(long pos, Int2ObjectMap<GameEventListenerRegistry> map, Operation<Void> original) {
		synchronized (this) {
			original.call(pos, map);
		}
	}

	@WrapMethod(method = "removeChunk", require = 1)
	private void rozbThreads$lockRemove(long pos, Operation<Void> original) {
		synchronized (this) {
			original.call(pos);
		}
	}

	@WrapMethod(method = "replace", require = 1)
	private void rozbThreads$lockReplace(long pos, Int2ObjectMap<GameEventListenerRegistry> map, Operation<Void> original) {
		synchronized (this) {
			original.call(pos, map);
		}
	}

	@WrapMethod(method = "get", require = 1)
	private Int2ObjectMap<GameEventListenerRegistry> rozbThreads$lockGet(long pos, Operation<Int2ObjectMap<GameEventListenerRegistry>> original) {
		synchronized (this) {
			return original.call(pos);
		}
	}
}
