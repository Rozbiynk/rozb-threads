package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.behavior.PoiCompetitorScan;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Этап 2.2: ванильные шаги спора за рабочее место — для {@link AreaPoiCompetitorMixin}. */
@Mixin(PoiCompetitorScan.class)
public interface AreaPoiCompetitorAccess {
	@Invoker("competesForSameJobsite")
	static boolean rozbThreads$competes(GlobalPos pos, Holder<PoiType> poiType, Villager nearbyVillager) {
		throw new AssertionError();
	}

	@Invoker("selectWinner")
	static Villager rozbThreads$selectWinner(Villager first, Villager second) {
		throw new AssertionError();
	}
}
