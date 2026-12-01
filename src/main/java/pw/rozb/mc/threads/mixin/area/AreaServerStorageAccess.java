package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MinecraftServer.class)
public interface AreaServerStorageAccess {
	@Accessor("storageSource")
	LevelStorageSource.LevelStorageAccess rozbThreads$storage();
}
