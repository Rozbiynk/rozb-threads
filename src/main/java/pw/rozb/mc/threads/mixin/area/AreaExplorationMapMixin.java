package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.functions.ExplorationMapFunction;
import org.spongepowered.asm.mixin.Mixin;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaRuntime;

/**
 * Этап 2.2: карта исследователя из потока области (п. 5).
 * Функция лута {@code exploration_map} ищет структуру в радиусе 50–100 чанков (читает и догружает чанки до стартов
 * структур, пишет счётчик ссылок старта), заводит карту и читает 16 384 биома вокруг цели — всё далеко за замком 3×3.
 * В поток области она попадает двумя путями: распаковка лут-таблицы сундука не игроком (взрыв ломает сундук,
 * компаратор, медный голем) и новые сделки картографа ({@code Villager.increaseMerchantCareer} → {@code updateTrades}).
 * Из потока области функция целиком исполняется главным потоком в точке безопасности: все области стоят, результат
 * нужен сразу, порядок и итог — как в ваниле.
 */
@Mixin(ExplorationMapFunction.class)
public abstract class AreaExplorationMapMixin {
	@WrapMethod(method = "run", require = 1)
	private ItemStack rozbThreads$atSafepoint(ItemStack stack, LootContext context, Operation<ItemStack> original) {
		if (AreaPhase.currentWorker() == null) return original.call(stack, context);
		return AreaRuntime.onMain(() -> original.call(stack, context));
	}
}
