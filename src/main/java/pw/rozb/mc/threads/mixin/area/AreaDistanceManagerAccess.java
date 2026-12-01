package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.SimulationChunkTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DistanceManager.class)
public interface AreaDistanceManagerAccess {
	@Accessor("simulationChunkTracker")
	SimulationChunkTracker rozbThreads$simulationChunkTracker();
}
