package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Этап 2.2: очередь соседских обновлений мира — для цепочек, доигрываемых на барьере ({@link AreaNeighborUpdaterMixin}). */
@Mixin(Level.class)
public interface AreaLevelNeighborUpdaterAccess {
	@Accessor("neighborUpdater")
	CollectingNeighborUpdater rozbThreads$neighborUpdater();
}
