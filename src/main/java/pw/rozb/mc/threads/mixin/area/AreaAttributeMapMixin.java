package pw.rozb.mc.threads.mixin.area;

import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaSpeedCache;

import java.util.Map;

/**
 * Этап 2.2: кэш наибольшего из атрибутов {@code MOVEMENT_SPEED} и {@code FLYING_SPEED} в {@link AttributeMap}.
 * Любое изменение значения любого {@code AttributeInstance} (база, модификаторы, {@code apply}, {@code replaceFrom})
 * вызывает {@code setDirty()} → {@link #onAttributeModified}, сбрасывая флаг. Чтение через {@link #attributes} и
 * {@link #supplier} не создаёт лишних {@code AttributeInstance} у мобов, чья скорость не менялась.
 */
@Mixin(AttributeMap.class)
public abstract class AreaAttributeMapMixin implements AreaSpeedCache {
	@Shadow
	@Final
	private Map<Holder<Attribute>, AttributeInstance> attributes;

	@Shadow
	@Final
	private AttributeSupplier supplier;

	@Unique
	private boolean rozbThreads$speedDirty = true;

	@Unique
	private double rozbThreads$maxSpeedAttr;

	@Inject(method = "onAttributeModified", at = @At("HEAD"))
	private void rozbThreads$invalidateSpeed(AttributeInstance instance, CallbackInfo ci) {
		Holder<Attribute> attr = instance.getAttribute();
		if (attr == Attributes.MOVEMENT_SPEED || attr == Attributes.FLYING_SPEED) {
			rozbThreads$speedDirty = true;
		}
	}

	@Override
	public double rozbThreads$maxSpeedAttr() {
		if (!rozbThreads$speedDirty) return rozbThreads$maxSpeedAttr;
		double walk = rozbThreads$read(Attributes.MOVEMENT_SPEED);
		double fly = rozbThreads$read(Attributes.FLYING_SPEED);
		double max = Math.max(walk, fly);
		rozbThreads$maxSpeedAttr = max;
		rozbThreads$speedDirty = false;
		return max;
	}

	@Unique
	private double rozbThreads$read(Holder<Attribute> attr) {
		AttributeInstance inst = attributes.get(attr);
		if (inst != null) return inst.getValue();
		return supplier.hasAttribute(attr) ? supplier.getValue(attr) : 0.0;
	}
}
