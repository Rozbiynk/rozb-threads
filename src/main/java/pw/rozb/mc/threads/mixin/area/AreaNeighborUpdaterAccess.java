package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(CollectingNeighborUpdater.class)
public interface AreaNeighborUpdaterAccess {
	@Invoker("addAndRun")
	void rozbThreads$addAndRun(BlockPos pos, CollectingNeighborUpdater.NeighborUpdates update);
}
