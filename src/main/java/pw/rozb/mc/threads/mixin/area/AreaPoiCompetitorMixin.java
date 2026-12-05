package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.PoiCompetitorScan;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaBarrier;
import pw.rozb.mc.threads.area.AreaGrid;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: житель за работой сверяет с соседями своё рабочее место — читает тип POI в его секции без проверки
 * расстояния . Рабочее место остаётся в памяти, даже если жителя увезли за
 * сотни блоков. Если оно вне замка 3×3 области, спор целиком исполняет главный поток на барьере того же тика, по тем же
 * ванильным правилам; соседи берутся из памяти жителя на момент барьера. Если до барьера житель сменил рабочее место
 * или исчез, спор не проводится.
 */
@Mixin(PoiCompetitorScan.class)
public abstract class AreaPoiCompetitorMixin {
	@WrapOperation(method = "lambda$create$2", require = 1, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/ai/village/poi/PoiManager;getType(Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;"))
	private static Optional<Holder<PoiType>> rozbThreads$farJobSite(PoiManager poi, BlockPos pos, Operation<Optional<Holder<PoiType>>> original,
		@Local(argsOnly = true) ServerLevel level, @Local(argsOnly = true) Villager body) {
		if (!(Thread.currentThread() instanceof AreaPhase.Worker w) || !w.inWork() || AreaGrid.owns(w.area(),
			SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()), AreaRuntime.areaSize())) {
			return original.call(poi, pos);
		}
		Optional<GlobalPos> site = body.getBrain().getMemory(MemoryModuleType.JOB_SITE);
		if (site.isEmpty()) return Optional.empty();
		GlobalPos at = site.get();
		AreaBarrier.world(() -> {
			if (body.isRemoved() || !body.getBrain().getMemory(MemoryModuleType.JOB_SITE).equals(Optional.of(at))) return;
			Optional<List<LivingEntity>> nearest = body.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES);
			if (nearest.isEmpty()) return;
			level.getPoiManager().getType(at.pos()).ifPresent(type -> nearest.get().stream()
				.filter(v -> v instanceof Villager && v != body)
				.map(v -> (Villager) v)
				.filter(LivingEntity::isAlive)
				.filter(v -> AreaPoiCompetitorAccess.rozbThreads$competes(at, type, v))
				.reduce(body, AreaPoiCompetitorAccess::rozbThreads$selectWinner));
		});
		// ванильный код при пустом ответе ничего не делает и возвращает true — как и без спора
		return Optional.empty();
	}
}
