package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import pw.rozb.mc.threads.area.AreaFollowRange;
import pw.rozb.mc.threads.area.AreaRanges;

/**
 * Этап 2.2: {@code follow_range} не больше того, что помещается в замок 3×3 ({@link AreaRanges}; «Дальность и
 * нарушения»). Предел стоит на пересчёте значения атрибута, а не на чтении NBT: так ограничено всё сразу — NBT при
 * загрузке, {@code /attribute}, {@code /data merge}, модификаторы из модов и зелий, бонус лидера зомби. Сохранённое
 * значение (база и модификаторы) не трогается: без этапа моб снова видит на прежнее расстояние. Пересчёт идёт только
 * после изменения атрибута, на чтение это ничего не добавляет. Строку в журнал пишет {@code AreaFollowRangeLogMixin}.
 */
@Mixin(AttributeInstance.class)
public abstract class AreaFollowRangeMixin implements AreaFollowRange {
	@Shadow
	@Final
	private Holder<Attribute> attribute;

	@Unique
	private double rozbThreads$unclamped = Double.NaN;

	@ModifyReturnValue(method = "calculateValue", at = @At("RETURN"), require = 1)
	private double rozbThreads$clampFollowRange(double value) {
		if (attribute != Attributes.FOLLOW_RANGE && !attribute.is(Attributes.FOLLOW_RANGE)) return value;
		rozbThreads$unclamped = value;
		return AreaRanges.clampFollowRange(value);
	}

	@Override
	public double rozbThreads$unclamped() {
		return rozbThreads$unclamped;
	}
}
