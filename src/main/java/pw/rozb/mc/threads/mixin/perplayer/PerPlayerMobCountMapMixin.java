package pw.rozb.mc.threads.mixin.perplayer;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.MobCategory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.area.PerPlayerCountAccess;
import pw.rozb.mc.threads.area.PerPlayerCountTable;

/**
 * Совместимость с fabric-per-player-spawns: таблица счётчиков «игрок × категория» мода заменяется на
 * {@link PerPlayerCountTable} — потокобезопасную, с атомарными инкрементами из потоков областей. Без мода миксин
 * не ставится ({@code @Pseudo}).
 */
@Pseudo
@Mixin(targets = "dev.lambdacraft.perplayerspawns.util.PlayerMobCountMap", remap = false)
public abstract class PerPlayerMobCountMapMixin implements PerPlayerCountAccess {
	@Unique
	private volatile PerPlayerCountTable rozbThreads$table = new PerPlayerCountTable(MobCategory.values().length);

	@WrapMethod(method = "getPlayerMobCount(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/MobCategory;)I", require = 0)
	private int rozbThreads$getCount(ServerPlayer playerEntity, MobCategory spawnGroup, Operation<Integer> original) {
		return rozbThreads$table.get(playerEntity, spawnGroup.ordinal());
	}

	@WrapMethod(method = "incrementPlayerMobCount(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/entity/MobCategory;)V", require = 0)
	private void rozbThreads$incrementCount(ServerPlayer playerEntity, MobCategory spawnGroup, Operation<Void> original) {
		rozbThreads$table.increment(playerEntity, spawnGroup.ordinal());
	}

	@Override
	public PerPlayerCountTable rozbThreads$table() {
		return rozbThreads$table;
	}

	@Override
	public void rozbThreads$shareFrom(PerPlayerCountAccess source) {
		this.rozbThreads$table = source.rozbThreads$table();
	}

	@Override
	public void rozbThreads$clear() {
		this.rozbThreads$table.clear();
	}
}