package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.monster.Phantom;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Этап 2.2: точка привязки фантома — для {@link AreaPhantomAnchorMixin}. */
@Mixin(Phantom.class)
public interface AreaPhantomAccess {
	@Accessor("anchorPoint")
	BlockPos rozbThreads$anchorPoint();

	@Accessor("anchorPoint")
	void rozbThreads$anchorPoint(BlockPos pos);
}
