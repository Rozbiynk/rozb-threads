package com.bawnorton.mixinsquared.api;

import java.util.List;

/**
 * Заглушка интерфейса MixinSquared (MIT, bawnorton) — только для сборки, в jar не попадает. На сервере настоящий класс
 * приносит C2ME (вложенный mixinsquared-fabric); нет MixinSquared — точка входа {@code mixinsquared} не загружается.
 */
public interface MixinCanceller {
	boolean shouldCancel(List<String> targetClassNames, String mixinClassName);
}
