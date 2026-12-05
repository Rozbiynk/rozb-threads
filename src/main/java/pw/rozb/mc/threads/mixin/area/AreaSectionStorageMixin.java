package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.SectionStorage;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;
import pw.rozb.mc.threads.area.AreaViolations;

import java.util.Optional;

/**
 * Этап 2.2: хранилище секций POI . Карта секций — одна на мир, с Lithium к
 * ней привязан ещё и индекс столбцов; читают её поиски POI всех потоков областей. Чтобы в фазе карта только читалась,
 * всё, что меняет её состав, поток области отдаёт главному потоку через точку безопасности (все области стоят):
 * ленивую загрузку POI чанка с диска и создание секции под новый POI. Содержимое секции закрыто замком 3×3.
 * Обращение к секции вне замка — нарушение.
 */
@Mixin(SectionStorage.class)
public abstract class AreaSectionStorageMixin<R, P> {
	@Shadow
	@Final
	private LongSet loadedChunks;

	@Shadow
	protected abstract @Nullable Optional<R> get(long sectionPos);

	@Inject(method = "getOrLoad", at = @At("HEAD"), require = 1)
	private void rozbThreads$checkLock(long sectionPos, CallbackInfoReturnable<Optional<R>> cir) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return;
		int cx = SectionPos.x(sectionPos), cz = SectionPos.z(sectionPos);
		if (!AreaGrid.owns(w.area(), cx, cz, AreaRuntime.areaSize())) AreaViolations.chunk(w, cx, cz, "обращение к POI");
	}

	@WrapMethod(method = "unpackChunk(Lnet/minecraft/world/level/ChunkPos;)V", require = 1)
	private void rozbThreads$loadAtSafepoint(ChunkPos chunkPos, Operation<Void> original) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) {
			original.call(chunkPos);
			return;
		}
		// в фазе набор загруженных чанков никто не меняет: чтение без замка; уже загружен — ваниль тоже сразу выходит
		if (loadedChunks.contains(chunkPos.pack())) return;
		AreaRuntime.safepoint(() -> original.call(chunkPos));
	}

	@WrapMethod(method = "getOrCreate", require = 1)
	private R rozbThreads$createAtSafepoint(long sectionPos, Operation<R> original) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) return original.call(sectionPos);
		Optional<R> have = get(sectionPos);
		if (have != null && have.isPresent()) return have.get();
		Object[] out = new Object[1];
		AreaRuntime.safepoint(() -> out[0] = original.call(sectionPos));
		@SuppressWarnings("unchecked")
		R r = (R) out[0];
		return r;
	}
}
