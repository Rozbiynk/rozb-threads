package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.Holder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaFollowRange;
import pw.rozb.mc.threads.area.AreaRanges;

/**
 * Этап 2.2: строка в журнал, когда {@code follow_range} сущности упёрся в предел замка ({@link AreaFollowRangeMixin}) —
 * одна на тип сущности за запуск. Изменённый атрибут сущность разбирает в конце своего тика
 * ({@code LivingEntity.refreshDirtyAttributes} → {@code onAttributeUpdated}): после загрузки из NBT, команды или мода.
 */
@Mixin(LivingEntity.class)
public abstract class AreaFollowRangeLogMixin {
	@Shadow
	public abstract @Nullable AttributeInstance getAttribute(Holder<Attribute> attribute);

	@Inject(method = "onAttributeUpdated", at = @At("HEAD"), require = 1)
	private void rozbThreads$logFollowRange(Holder<Attribute> attribute, CallbackInfo ci) {
		if (attribute != Attributes.FOLLOW_RANGE && !attribute.is(Attributes.FOLLOW_RANGE)) return;
		AttributeInstance a = getAttribute(Attributes.FOLLOW_RANGE);
		if (a == null) return;
		double value = a.getValue();
		double raw = a instanceof AreaFollowRange f ? f.rozbThreads$unclamped() : value;
		if (!(raw > value)) return;
		AreaRanges.followRangeClamped(((LivingEntity) (Object) this).getType().toShortString(), raw, value);
	}
}
