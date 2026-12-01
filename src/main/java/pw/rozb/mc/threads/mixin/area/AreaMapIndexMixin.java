package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapIndex;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Этап 2.2: счётчик номеров карт — один на сервер, а новую карту заводит и поток области (сделка картографа). Два
 * потока без замка получили бы один номер на две карты.
 */
@Mixin(MapIndex.class)
public abstract class AreaMapIndexMixin {
	@WrapMethod(method = "getNextMapId", require = 1)
	private MapId rozbThreads$lockNextMapId(Operation<MapId> original) {
		synchronized (this) {
			return original.call();
		}
	}
}
