package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.Optional;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.GoToPotentialJobSite;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: житель бросает путь к будущему рабочему месту ({@code GoToPotentialJobSite.stop}) — отдаёт билет POI по
 * позиции из памяти: {@code exists} и {@code release} в мире из памяти, без проверки расстояния. Житель-пассажир
 * вагонетки или лодки увозит память за пределы замка 3×3 . Тогда отказ от POI
 * исполняет главный поток на барьере по позиции, взятой из памяти до её стирания; память поток области стирает сам,
 * как ваниль.
 *
 * <p>Жив ли житель к барьеру, не проверяется: билет принадлежит памяти, а она уже стёрта — смерть жителя
 * ({@code releaseAllPois}) его не вернёт, и пропуск оставил бы место занятым навсегда (свободные билеты сохраняются в
 * POI). Повторно взять то же место до барьера нельзя: билет ещё занят. Мир POI — из позиции в памяти, как у ванили; его
 * нет (мир выгружен) — отказа нет, как у ванили.
 */
@Mixin(GoToPotentialJobSite.class)
public abstract class AreaPotentialJobSiteMixin {
	@WrapMethod(method = "stop(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/npc/villager/Villager;J)V", require = 1)
	private void rozbThreads$farStop(ServerLevel level, Villager body, long timestamp, Operation<Void> original) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork()) {
			original.call(level, body, timestamp);
			return;
		}
		Optional<GlobalPos> memory = body.getBrain().getMemory(MemoryModuleType.POTENTIAL_JOB_SITE);
		if (memory.isEmpty()) {
			original.call(level, body, timestamp);
			return;
		}
		GlobalPos at = memory.get();
		if (at.dimension() == level.dimension() && AreaGrid.owns(w.area(), SectionPos.blockToSectionCoord(at.pos().getX()),
			SectionPos.blockToSectionCoord(at.pos().getZ()), AreaRuntime.areaSize())) {
			original.call(level, body, timestamp);
			return;
		}
		AreaBarrier.world(() -> {
			// то же, что ванильный stop, по позиции из памяти до её стирания
			ServerLevel poiLevel = level.getServer().getLevel(at.dimension());
			if (poiLevel == null) return;
			PoiManager manager = poiLevel.getPoiManager();
			if (manager.exists(at.pos(), p -> true)) manager.release(at.pos());
			level.debugSynchronizers().updatePoi(at.pos());
		});
		body.getBrain().eraseMemory(MemoryModuleType.POTENTIAL_JOB_SITE);
	}
}
