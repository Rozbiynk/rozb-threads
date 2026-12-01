package pw.rozb.mc.threads.mixin.area;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntityLookup;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Этап 2.2: реестр сущностей мира по номеру и UUID — добавляют и удаляют потоки разных областей, читают все. Карты
 * заменяются потокобезопасными; порядок обхода всех сущностей (по появлению) сохраняется. Обход всего реестра
 * ({@code getAllEntities}, выборка по типу без коробки) — работа главного потока вне фазы: из области это нарушение.
 */
@Mixin(EntityLookup.class)
public abstract class AreaEntityLookupMixin<T extends EntityAccess> {
	@Shadow
	@Final
	@Mutable
	private Int2ObjectMap<T> byId;
	@Shadow
	@Final
	@Mutable
	private Map<UUID, T> byUuid;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrent(CallbackInfo ci) {
		Int2ObjectLinkedOpenHashMap<T> ids = new Int2ObjectLinkedOpenHashMap<>();
		ids.putAll(byId);
		byId = Int2ObjectMaps.synchronize(ids);
		byUuid = new ConcurrentHashMap<>(byUuid);
	}
}
