package pw.rozb.mc.threads.mixin.ledger;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pw.rozb.mc.threads.ledger.LedgerOptim;

import javax.sql.DataSource;

/** Настройка PRAGMA в встроенном {@code SQLiteDataSource} у {@code Ledger.DatabaseManager}. */
@Pseudo
@Mixin(targets = "com.github.quiltservertools.ledger.database.DatabaseManager")
public abstract class LedgerDatabaseMixin {
	@Inject(method = "getDefaultDatasource()Ljavax/sql/DataSource;", at = @At("RETURN"), remap = false, require = 0)
	private void rozbThreads$tuneSqlite(CallbackInfoReturnable<DataSource> cir) {
		LedgerOptim.tuneSqliteDataSource(cir.getReturnValue());
	}
}
