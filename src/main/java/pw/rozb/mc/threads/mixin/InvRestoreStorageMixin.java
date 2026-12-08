package pw.rozb.mc.threads.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.save.InvRestoreCache;

import java.util.UUID;

/**
 * Точечный перехват {@code NbtCodecDataStorage} из {@code player-data-api} (ставится только при загруженном
 * {@code invrestore} и ключе {@code stages.cheap.invRestoreCache}). Логика и фильтр по целевому хранилищу —
 * в {@link InvRestoreCache}.
 */
@Pseudo
@Mixin(targets = "eu.pb4.playerdata.api.storage.NbtCodecDataStorage")
public abstract class InvRestoreStorageMixin {
	@Inject(method = "save(Lnet/minecraft/server/MinecraftServer;Ljava/util/UUID;Ljava/lang/Object;)Z",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void rozbThreads$invRestoreSave(MinecraftServer server, UUID player, Object settings,
			CallbackInfoReturnable<Boolean> cir) {
		Boolean res = InvRestoreCache.trySave(this, server, player, settings);
		if (res != null) cir.setReturnValue(res);
	}

	@Inject(method = "load(Lnet/minecraft/server/MinecraftServer;Ljava/util/UUID;)Ljava/lang/Object;",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void rozbThreads$invRestoreLoad(MinecraftServer server, UUID player, CallbackInfoReturnable<Object> cir) {
		InvRestoreCache.LoadResult res = InvRestoreCache.tryLoad(this, server, player);
		if (res != null) cir.setReturnValue(res.value());
	}
}
