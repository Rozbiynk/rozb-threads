package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.LocalMobCapCalculator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** Счётчики мобов по игрокам — только для сверки параллельного счёта с ванильным. */
@Mixin(LocalMobCapCalculator.class)
public interface AreaLocalMobCapAccess {
	@Accessor("playerMobCounts")
	Map<ServerPlayer, Object> rozbThreads$playerMobCounts();
}
