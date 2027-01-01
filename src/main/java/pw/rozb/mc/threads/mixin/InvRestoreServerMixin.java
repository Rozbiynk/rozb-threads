package pw.rozb.mc.threads.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.save.InvRestoreCache;

/**
 * Барьер {@link InvRestoreCache#drainAll()} на ручном {@code /save-all} ({@code saveEverything}), не затрагивая
 * плановое автосохранение ({@code autoSave}). Ставится независимо от {@code autosave.*} — только при включённом
 * {@code stages.cheap.invRestoreCache} и загруженном {@code invrestore}.
 */
@Mixin(MinecraftServer.class)
public abstract class InvRestoreServerMixin {
	@WrapMethod(method = "autoSave", require = 0)
	private void rozbThreads$invRestoreAutoSave(Operation<Void> original) {
		InvRestoreCache.beginAutoSave();
		try {
			original.call();
		} finally {
			InvRestoreCache.endAutoSave();
		}
	}

	@Inject(method = "saveEverything(ZZZ)Z", at = @At("RETURN"), require = 0)
	private void rozbThreads$invRestoreSaveEverything(boolean suppressLogs, boolean flush, boolean force,
			CallbackInfoReturnable<Boolean> cir) {
		if (!InvRestoreCache.inAutoSave()) {
			InvRestoreCache.drainAll();
		}
	}
}
