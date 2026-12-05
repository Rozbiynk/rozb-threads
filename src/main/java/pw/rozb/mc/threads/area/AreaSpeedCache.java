package pw.rozb.mc.threads.area;

/**
 * Кэш максимального атрибута скорости ({@code MOVEMENT_SPEED}, {@code FLYING_SPEED}) прямо в {@code AttributeMap}
 * (миксин {@code AreaAttributeMapMixin}): на 99,9% мобов и тиков {@code AreaEntities.fast} читает одно поле
 * {@code double} без поиска в карте атрибутов и без принудительного создания {@code AttributeInstance}.
 */
public interface AreaSpeedCache {
	double rozbThreads$maxSpeedAttr();
}
