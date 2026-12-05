package pw.rozb.mc.threads.mixin.area;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Этап 2.2: замок на данных карты . Одна карта бывает в рамках в разных
 * областях и в руках игроков; рамка тикает в потоке области, и сломанная рамка (взрыв, моб) снимает свою метку с карты
 * прямо оттуда. Все входы, которые меняют или читают списки держателей, метки и цвета, идут под замком на объекте
 * карты. Замок листовой: внутри нет ожидания других потоков. На этапе 1 замок не понадобился — трекеры рамок фаза
 * трекера отдаёт главному потоку ({@code TrackerRuntime.mainOnly}).
 */
@Mixin(MapItemSavedData.class)
public abstract class AreaMapDataMixin {
	@WrapMethod(method = "tickCarriedBy", require = 1)
	private void rozbThreads$lockTickCarriedBy(Player player, ItemStack stack, ItemFrame frame, Operation<Void> original) {
		synchronized (this) {
			original.call(player, stack, frame);
		}
	}

	@WrapMethod(method = "getUpdatePacket", require = 1)
	private Packet<?> rozbThreads$lockUpdatePacket(MapId id, Player player, Operation<Packet<?>> original) {
		synchronized (this) {
			return original.call(id, player);
		}
	}

	@WrapMethod(method = "getHoldingPlayer", require = 1)
	private MapItemSavedData.HoldingPlayer rozbThreads$lockHoldingPlayer(Player player,
			Operation<MapItemSavedData.HoldingPlayer> original) {
		synchronized (this) {
			return original.call(player);
		}
	}

	@WrapMethod(method = "removedFromFrame", require = 1)
	private void rozbThreads$lockRemovedFromFrame(BlockPos pos, int entityId, Operation<Void> original) {
		synchronized (this) {
			original.call(pos, entityId);
		}
	}

	@WrapMethod(method = "toggleBanner", require = 1)
	private boolean rozbThreads$lockToggleBanner(LevelAccessor level, BlockPos pos, Operation<Boolean> original) {
		synchronized (this) {
			return original.call(level, pos);
		}
	}

	@WrapMethod(method = "checkBanners", require = 1)
	private void rozbThreads$lockCheckBanners(BlockGetter level, int x, int z, Operation<Void> original) {
		synchronized (this) {
			original.call(level, x, z);
		}
	}

	@WrapMethod(method = "updateColor", require = 1)
	private boolean rozbThreads$lockUpdateColor(int x, int y, byte color, Operation<Boolean> original) {
		synchronized (this) {
			return original.call(x, y, color);
		}
	}

	@WrapMethod(method = "setColor", require = 1)
	private void rozbThreads$lockSetColor(int x, int y, byte color, Operation<Void> original) {
		synchronized (this) {
			original.call(x, y, color);
		}
	}

	@WrapMethod(method = "isTrackedCountOverLimit", require = 1)
	private boolean rozbThreads$lockTrackedCount(int limit, Operation<Boolean> original) {
		synchronized (this) {
			return original.call(limit);
		}
	}
}
