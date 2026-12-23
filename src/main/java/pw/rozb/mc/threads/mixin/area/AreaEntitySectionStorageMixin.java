package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import net.minecraft.core.SectionPos;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.level.ChunkPos;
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
import pw.rozb.mc.threads.area.AreaViolations;
import pw.rozb.mc.threads.area.util.ConcurrentLong2ObjectMap;
import pw.rozb.mc.threads.area.util.ConcurrentLongSortedSet;
import pw.rozb.mc.threads.area.util.SectionColumnMask;

/**
 * Этап 2.2: карта секций сущностей мира и её индекс — общие на мир, а читают их выборки сущностей всех
 * потоков областей . Обе коллекции заменяются потокобезопасными;
 * создание и удаление секции — под одним листовым замком. Содержимое секции закрыто замком 3×3.
 *
 * <p>Для выборок по коробке {@link #rozbThreads$checkBoxAndScan} проверяет границы замка 3×3 и для всех рабочих
 * коробок до 16×16 чанков обходит секции напрямую через карту колонок {@link SectionColumnMask} (без блокировок,
 * аллокаций и {@code ConcurrentSkipListSet.subSet}, в строго ванильном порядке {@code SectionPos.asLong}).
 */
@Mixin(EntitySectionStorage.class)
public abstract class AreaEntitySectionStorageMixin<T extends EntityAccess> {
	/** Порог площади коробки в чанках для прямого обхода по колонкам (покрывает весь замок 3×3 и поиск целей). */
	@Unique
	private static final long ROZB_MAX_COLUMN_SCAN = 256L;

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
	@Unique
	private final ConcurrentLong2ObjectMap<SectionColumnMask> rozbThreads$columns = new ConcurrentLong2ObjectMap<>();

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$concurrent(CallbackInfo ci) {
		ConcurrentLong2ObjectMap<EntitySection<T>> map = new ConcurrentLong2ObjectMap<>();
		map.putAll(sections);
		sections = map;
		ConcurrentLongSortedSet ids = new ConcurrentLongSortedSet();
		for (LongIterator it = sectionIds.iterator(); it.hasNext(); ) {
			long k = it.nextLong();
			ids.add(k);
			rozbThreads$columnAdd(k);
		}
		sectionIds = ids;
	}

	@Unique
	private void rozbThreads$columnAdd(long sectionKey) {
		long colKey = ChunkPos.pack(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
		SectionColumnMask col = rozbThreads$columns.get(colKey);
		if (col == null) {
			col = new SectionColumnMask();
			rozbThreads$columns.put(colKey, col);
		}
		col.add(SectionPos.y(sectionKey));
	}

	@Unique
	private void rozbThreads$columnRemove(long sectionKey) {
		long colKey = ChunkPos.pack(SectionPos.x(sectionKey), SectionPos.z(sectionKey));
		SectionColumnMask col = rozbThreads$columns.get(colKey);
		if (col != null && col.remove(SectionPos.y(sectionKey))) {
			rozbThreads$columns.remove(colKey);
		}
	}

	@WrapMethod(method = "getOrCreateSection", require = 1)
	private EntitySection<T> rozbThreads$create(long key, Operation<EntitySection<T>> original) {
		EntitySection<T> s = sections.get(key);
		if (s != null) return s;
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$structure) {
			boolean existed = sections.containsKey(key);
			EntitySection<T> created = original.call(key);
			if (!existed && created != null) rozbThreads$columnAdd(key);
			return created;
		}
	}

	@WrapMethod(method = "remove", require = 1)
	private void rozbThreads$remove(long sectionKey, Operation<Void> original) {
		pw.rozb.mc.threads.area.AreaShake.worker();
		synchronized (rozbThreads$structure) {
			original.call(sectionKey);
			if (!sections.containsKey(sectionKey)) rozbThreads$columnRemove(sectionKey);
		}
	}

	@WrapMethod(method = "forEachAccessibleNonEmptySection", require = 1)
	private void rozbThreads$checkBoxAndScan(AABB bb, AbortableIterationConsumer<EntitySection<T>> output, Operation<Void> original) {
		int x0 = SectionPos.posToSectionCoord(bb.minX - 2.0);
		int y0 = SectionPos.posToSectionCoord(bb.minY - 4.0);
		int z0 = SectionPos.posToSectionCoord(bb.minZ - 2.0);
		int x1 = SectionPos.posToSectionCoord(bb.maxX + 2.0);
		int y1 = SectionPos.posToSectionCoord(bb.maxY + 0.0);
		int z1 = SectionPos.posToSectionCoord(bb.maxZ + 2.0);
		if (Thread.currentThread() instanceof AreaPhase.Worker w && w.inWork()) {
			int size = w.areaSize();
			if (!AreaGrid.owns(w.area(), x0, z0, size)) AreaViolations.chunk(w, x0, z0, "выборка сущностей");
			else if (!AreaGrid.owns(w.area(), x1, z1, size)) AreaViolations.chunk(w, x1, z1, "выборка сущностей");
		}
		long dx = (long) x1 - x0 + 1;
		long dz = (long) z1 - z0 + 1;
		if (dx <= 0 || dz <= 0 || y0 > y1 || dx * dz > ROZB_MAX_COLUMN_SCAN) {
			original.call(bb, output);
			return;
		}
		// ванильный порядок SectionPos.asLong: по x, внутри x сначала z >= 0 по возрастанию, затем z < 0 по возрастанию
		if (SectionColumnMask.single(x0, y0, z0, x1, y1, z1)) {
			rozbThreads$visitSection(x0, y0, z0, output);
			return;
		}
		int zPosLo = Math.max(z0, 0);
		int zNegHi = Math.min(z1, -1);
		for (int x = x0; x <= x1; x++) {
			for (int z = zPosLo; z <= z1; z++) {
				if (!rozbThreads$scanColumn(x, z, y0, y1, output)) return;
			}
			for (int z = z0; z <= zNegHi; z++) {
				if (!rozbThreads$scanColumn(x, z, y0, y1, output)) return;
			}
		}
	}

	@Unique
	private boolean rozbThreads$scanColumn(int x, int z, int y0, int y1, AbortableIterationConsumer<EntitySection<T>> output) {
		SectionColumnMask col = rozbThreads$columns.get(ChunkPos.pack(x, z));
		if (col == null) return true;
		long m = col.mask();
		// 1. y ∈ [0..31]
		if (y1 >= 0 && y0 < 32) {
			long bits = m & SectionColumnMask.bitRange(Math.max(0, y0), Math.min(31, y1));
			while (bits != 0L) {
				int sy = Long.numberOfTrailingZeros(bits);
				bits &= bits - 1L;
				if (!rozbThreads$visitSection(x, sy, z, output)) return false;
			}
		}
		// 2. y >= 32 (редко)
		int[] pos = col.extraPos();
		if (pos.length != 0 && y1 >= 32) {
			for (int sy : pos) {
				if (sy > y1) break;
				if (sy >= y0 && !rozbThreads$visitSection(x, sy, z, output)) return false;
			}
		}
		// 3. y < -32 (редко)
		int[] neg = col.extraNeg();
		if (neg.length != 0 && y0 < -32) {
			for (int sy : neg) {
				if (sy > y1) break;
				if (sy >= y0 && !rozbThreads$visitSection(x, sy, z, output)) return false;
			}
		}
		// 4. y ∈ [-32..-1] (биты 32..63)
		if (y0 < 0 && y1 >= -32) {
			long bits = m & SectionColumnMask.bitRange(Math.max(-32, y0) + 64, Math.min(-1, y1) + 64);
			while (bits != 0L) {
				int bit = Long.numberOfTrailingZeros(bits);
				bits &= bits - 1L;
				if (!rozbThreads$visitSection(x, bit - 64, z, output)) return false;
			}
		}
		return true;
	}

	@Unique
	private boolean rozbThreads$visitSection(int x, int y, int z, AbortableIterationConsumer<EntitySection<T>> output) {
		EntitySection<T> s = sections.get(SectionPos.asLong(x, y, z));
		if (s != null && !s.isEmpty() && s.getStatus().isAccessible()) {
			return !output.accept(s).shouldAbort();
		}
		return true;
	}
}
