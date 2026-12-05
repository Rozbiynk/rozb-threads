package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Этап 2.2: кэш сохранённых данных мира (рейды, карты, случайные последовательности) — к нему обращаются сущности из
 * разных областей . Сами объекты данных закрываются своими замками.
 */
@Mixin(SavedDataStorage.class)
public abstract class AreaSavedDataStorageMixin {
	@Shadow
	@Final
	@Mutable
	private Map<SavedDataType<?>, Optional<SavedData>> cache;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrentCache(CallbackInfo ci) {
		cache = new ConcurrentHashMap<>(cache);
	}
}
