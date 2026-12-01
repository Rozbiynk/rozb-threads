package pw.rozb.mc.threads.mixin.area;

import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import net.minecraft.server.level.SimulationChunkTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Чанки в дальности симуляции: по этой карте C2ME отбирает сущности для счёта мобов. */
@Mixin(SimulationChunkTracker.class)
public interface AreaSimulationTrackerAccess {
	@Accessor("chunks")
	Long2ByteMap rozbThreads$chunks();
}
