package pw.rozb.mc.threads.area;

import pw.rozb.mc.threads.AreaAsyncGuard;
import com.bawnorton.mixinsquared.api.MixinCanceller;
import net.fabricmc.loader.api.FabricLoader;
import pw.rozb.mc.threads.tracker.TrackerGate;

import java.util.List;

/**
 * Отмена двух миксинов C2ME, которые бросают исключение вне главного потока : ловец
 * {@code addEntity/removeEntity/setChunkUnsaved} и проверяемая случайность мира. Только с {@code stages.entities}:
 * без этапа защита C2ME остаётся. Точка входа {@code mixinsquared}; сработала ли отмена, при старте сервера проверяет
 * {@link AreaStartupCheck} по самим классам.
 */
public final class AreaCanceller implements MixinCanceller {
	private static Boolean enabled;

	private static boolean enabled() {
		Boolean e = enabled;
		if (e == null) {
			e = AreaAsyncGuard.entities(pw.rozb.mc.threads.EarlyConfig.load(FabricLoader.getInstance().getConfigDir().resolve("rozb_threads")
				.resolve("config.json")).stages().entities());
			enabled = e;
		}
		return e;
	}

	@Override
	public boolean shouldCancel(List<String> targetClassNames, String mixinClassName) {
		if (!AreaStartupCheck.C2ME_CATCHER.equals(mixinClassName) && !AreaStartupCheck.C2ME_RANDOM.equals(mixinClassName)) return false;
		return enabled();
	}
}
