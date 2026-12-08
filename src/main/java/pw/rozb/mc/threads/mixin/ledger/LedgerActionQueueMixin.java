package pw.rozb.mc.threads.mixin.ledger;

import com.github.quiltservertools.ledger.actions.ActionType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.ledger.LedgerOptim;

import java.util.concurrent.LinkedBlockingQueue;

/** Быстрая O(1) проверка чёрных списков при постановке действия в очередь {@code Ledger.ActionQueueService}. */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.database.ActionQueueService")
public abstract class LedgerActionQueueMixin {
	@Shadow(remap = false)
	@Final
	private static LinkedBlockingQueue<ActionType> queue;

	@Inject(method = "addToQueue(Lcom/github/quiltservertools/ledger/actions/ActionType;)Z",
		at = @At("HEAD"), cancellable = true, remap = false, require = 0)
	private void rozbThreads$fastAddToQueue(ActionType action, CallbackInfoReturnable<Boolean> cir) {
		Boolean blacklisted = LedgerOptim.checkActionBlacklisted(action);
		if (blacklisted != null) {
			cir.setReturnValue(blacklisted ? Boolean.FALSE : queue.add(action));
		}
	}
}
