package pw.rozb.mc.threads.mixin.area;

import net.minecraft.world.entity.ai.behavior.TransportItemsBetweenContainers;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Якорь для правки Ledger у медного голема ({@link pw.rozb.mc.threads.area.LedgerGolemMap}): своих вставок нет. Нужен
 * ради {@code ThreadsMixinPlugin.postApply} этого класса — к нему миксин Ledger (приоритет 1000, ниже нашего) уже влит,
 * и плагин переписывает его обращения к статическому {@code WeakHashMap} на синхронизированные. Без Ledger переписывать
 * нечего, миксин ничего не меняет.
 */
@Mixin(value = TransportItemsBetweenContainers.class, priority = 2000)
public abstract class AreaLedgerGolemMixin {
}
