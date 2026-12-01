package pw.rozb.mc.threads.mixin.area;

import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import pw.rozb.mc.threads.area.AreaNavigationSet;

/**
 * Этап 2.2, Lithium: набор активных навигаций мира подменяется на {@link AreaNavigationSet}. Набор создаёт
 * конструктор данных мира Lithium ({@code new ReferenceOpenHashSet<>()}), тип поля — конкретный класс, поэтому наш
 * набор — его наследник. Без Lithium миксин не ставится.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.lithium.common.world.LithiumData$Data", remap = false)
public abstract class AreaLithiumDataMixin {
	@ModifyArg(method = "<init>(Lnet/minecraft/core/HolderLookup$Provider;)V", at = @At(value = "INVOKE",
		target = "Lnet/caffeinemc/mods/lithium/common/world/LithiumData$Data;<init>(Lnet/caffeinemc/mods/lithium/common/world/GameEventDispatcherStorage;Lnet/minecraft/world/item/ItemStack;Lit/unimi/dsi/fastutil/objects/ReferenceOpenHashSet;Lnet/caffeinemc/mods/lithium/common/util/deduplication/LithiumInterner;Lnet/caffeinemc/mods/lithium/common/util/deduplication/LithiumInterner;Lit/unimi/dsi/fastutil/longs/Long2ReferenceOpenHashMap;)V"),
		index = 2, require = 1)
	private static ReferenceOpenHashSet<PathNavigation> rozbThreads$areaNavigations(ReferenceOpenHashSet<PathNavigation> original) {
		AreaNavigationSet set = new AreaNavigationSet();
		set.addAll(original);
		return set;
	}
}
