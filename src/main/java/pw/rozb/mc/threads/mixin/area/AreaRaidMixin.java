package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.entity.raid.Raider;
import org.spongepowered.asm.mixin.Mixin;

import java.util.Set;

/**
 * Этап 2.2: рейд — общий объект, а его рейдеры тикают в потоках областей и могут оказаться в разных областях
 * . Методы рейда, которые зовут рейдеры (состав волн, вожаки, полоса
 * здоровья, герои деревни), — под листовым замком на объекте рейда. {@code Raids.tick} и сам {@code Raid.tick}
 * исполняет главный поток до фазы областей.
 */
@Mixin(Raid.class)
public abstract class AreaRaidMixin {
	@WrapMethod(method = "joinRaid", require = 1)
	private void rozbThreads$join(ServerLevel level, int group, Raider raider, BlockPos pos, boolean exists, Operation<Void> original) {
		synchronized (this) {
			original.call(level, group, raider, pos, exists);
		}
	}

	@WrapMethod(method = "updateBossbar", require = 1)
	private void rozbThreads$bossbar(Operation<Void> original) {
		synchronized (this) {
			original.call();
		}
	}

	@WrapMethod(method = "removeFromRaid", require = 1)
	private void rozbThreads$remove(ServerLevel level, Raider raider, boolean fromTotalHealth, Operation<Void> original) {
		synchronized (this) {
			original.call(level, raider, fromTotalHealth);
		}
	}

	@WrapMethod(method = "getLeader", require = 1)
	private Raider rozbThreads$leader(int wave, Operation<Raider> original) {
		synchronized (this) {
			return original.call(wave);
		}
	}

	@WrapMethod(method = "addWaveMob(Lnet/minecraft/server/level/ServerLevel;ILnet/minecraft/world/entity/raid/Raider;Z)Z", require = 1)
	private boolean rozbThreads$addWaveMob(ServerLevel level, int wave, Raider raider, boolean updateHealth, Operation<Boolean> original) {
		synchronized (this) {
			return original.call(level, wave, raider, updateHealth);
		}
	}

	@WrapMethod(method = "setLeader", require = 1)
	private void rozbThreads$setLeader(int wave, Raider raider, Operation<Void> original) {
		synchronized (this) {
			original.call(wave, raider);
		}
	}

	@WrapMethod(method = "removeLeader", require = 1)
	private void rozbThreads$removeLeader(int wave, Operation<Void> original) {
		synchronized (this) {
			original.call(wave);
		}
	}

	@WrapMethod(method = "getAllRaiders", require = 1)
	private Set<Raider> rozbThreads$allRaiders(Operation<Set<Raider>> original) {
		synchronized (this) {
			return original.call();
		}
	}

	@WrapMethod(method = "getHealthOfLivingRaiders", require = 1)
	private float rozbThreads$health(Operation<Float> original) {
		synchronized (this) {
			return original.call();
		}
	}

	@WrapMethod(method = "getTotalRaidersAlive", require = 1)
	private int rozbThreads$alive(Operation<Integer> original) {
		synchronized (this) {
			return original.call();
		}
	}

	@WrapMethod(method = "addHeroOfTheVillage", require = 1)
	private void rozbThreads$hero(Entity killer, Operation<Void> original) {
		synchronized (this) {
			original.call(killer);
		}
	}
}
