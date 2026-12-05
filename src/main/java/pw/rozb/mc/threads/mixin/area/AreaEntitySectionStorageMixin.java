package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import net.minecraft.core.SectionPos;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.entity.EntityAccess;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;
import pw.rozb.mc.threads.area.AreaViolations;
import pw.rozb.mc.threads.area.util.ConcurrentLong2ObjectMap;
import pw.rozb.mc.threads.area.util.ConcurrentLongSortedSet;

/**
 * Этап 2.2: карта секций сущностей мира и её упорядоченный индекс — общие на мир, а читают их выборки сущностей всех
 * потоков областей . Обе коллекции заменяются потокобезопасными;
 * создание и удаление секции (две коллекции разом) — под одним листовым замком. Содержимое секции закрыто замком 3×3.
 *
 * <p>Здесь же точка проверки нарушений: выборка сущностей из потока области по коробке, которая выходит за замок 3×3
 * (взрыв большой силы, дальний поиск цели), читает и трогает чужие сущности.
 */
@Mixin(EntitySectionStorage.class)
public abstract class AreaEntitySectionStorageMixin<T extends EntityAccess> {
	@Shadow
	@Final
	@Mutable
	private Long2ObjectMap<EntitySection<T>> sections;
	@Shadow
	@Final
	@Mutable
	private LongSortedSet sectionIds;
	@Unique
	private final Object rozbThreads$structure = new Object();

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrent(CallbackInfo ci) {
		ConcurrentLong2ObjectMap<EntitySection<T>> map = new ConcurrentLong2ObjectMap<>();
		map.putAll(sections);
		sections = map;
		ConcurrentLongSortedSet ids = new ConcurrentLongSortedSet();
		ids.addAll(sectionIds);
		sectionIds = ids;
	}

	@WrapMethod(method = "getOrCreateSection", require = 1)
	private EntitySection<T> rozbThreads$create(long key, Operation<EntitySection<T>> original) {
		EntitySection<T> s = sections.get(key);
		if (s != null) return s;
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$structure) {
			return original.call(key);
		}
	}

	@WrapMethod(method = "remove", require = 1)
	private void rozbThreads$remove(long sectionKey, Operation<Void> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$structure) {
			original.call(sectionKey);
		}
	}

	@Inject(method = "forEachAccessibleNonEmptySection", at = @At("HEAD"), require = 1)
	private void rozbThreads$checkBox(AABB bb, AbortableIterationConsumer<EntitySection<T>> output, CallbackInfo ci) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		int size = AreaRuntime.areaSize();
		// те же границы, что у ванильного обхода: коробка плюс 2 блока по горизонтали
		int x0 = SectionPos.posToSectionCoord(bb.minX - 2.0), z0 = SectionPos.posToSectionCoord(bb.minZ - 2.0);
		int x1 = SectionPos.posToSectionCoord(bb.maxX + 2.0), z1 = SectionPos.posToSectionCoord(bb.maxZ + 2.0);
		if (!AreaGrid.owns(w.area(), x0, z0, size)) AreaViolations.chunk(w, x0, z0, "выборка сущностей");
		else if (!AreaGrid.owns(w.area(), x1, z1, size)) AreaViolations.chunk(w, x1, z1, "выборка сущностей");
	}
}
