package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.animal.bee.Bee;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Этап 2.2: сброс запомненного цветка пчелы — для {@link AreaBeeFlowerMixin}. */
@Mixin(Bee.class)
public interface AreaBeeAccess {
	@Invoker("dropFlower")
	void rozbThreads$dropFlower();
}
