package pw.rozb.mc.threads.mixin.tracker;

import net.minecraft.util.debug.LevelDebugSynchronizers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Этап 1: {@code updatePlayer}/{@code removePlayer} зовут {@code LevelDebugSynchronizers} мира — без подписчиков
 * отладки ({@code sleeping}) это пустые вызовы, с ними — общая на мир структура. Режим {@code full} в такой тик
 * работает как {@code compute} (изменения трекеров — на главном потоке).
 */
@Mixin(LevelDebugSynchronizers.class)
public interface TrackerDebugSyncAccess {
	@Accessor("sleeping")
	boolean rozbThreads$sleeping();
}
