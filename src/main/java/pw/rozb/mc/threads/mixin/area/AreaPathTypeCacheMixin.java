package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pw.rozb.mc.threads.area.AreaPathTypes;

/**
 * Этап 2.2: кэш типов пути мира — по областям. Кэш берут через {@code getPathTypeCache} (поиск пути) и сбрасывают в
 * {@code sendBlockUpdated} прямо из поля, поэтому подменяется сам объект в поле — на {@link AreaPathTypes}.
 */
@Mixin(ServerLevel.class)
public abstract class AreaPathTypeCacheMixin {
	@Shadow
	@Final
	@Mutable
	private PathTypeCache pathTypesByPosCache;

	@Inject(method = "<init>", at = @At("TAIL"), require = 1)
	private void rozbThreads$pathTypesPerArea(CallbackInfo ci) {
		pathTypesByPosCache = new AreaPathTypes();
	}
}
