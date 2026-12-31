package pw.rozb.mc.threads.mixin.vmpfix;

import net.minecraft.server.level.DistanceManager;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Якорь для исправления {@code fixes.vmpTicketLevels} ({@link pw.rozb.mc.threads.vmpfix.VmpTicketLevels}): своих
 * вставок нет. Нужен ради {@code postApply} после VMP (приоритет 1000) и C2ME (приоритет 1051) на
 * {@code DistanceManager.tickTickets}, где переписывается заглушка {@code Integer.MAX_VALUE - 1}.
 */
@Mixin(value = DistanceManager.class, priority = 2000)
public abstract class VmpTicketLevelsMixin {
}
