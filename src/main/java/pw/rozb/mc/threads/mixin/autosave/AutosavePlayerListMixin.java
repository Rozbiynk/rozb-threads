package pw.rozb.mc.threads.mixin.autosave;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import pw.rozb.mc.threads.save.AsyncSave;
import pw.rozb.mc.threads.save.SpreadPlayers;
import pw.rozb.mc.threads.save.SpreadSave;

import java.util.List;
import java.util.UUID;

/**
 * Растянутое плановое автосохранение данных игроков ({@code autosave.spread && autosave.spreadPlayers}): при
 * плановом {@code saveAll()} запоминает UUID игроков и сохраняет по очереди тем же {@code save(ServerPlayer)} в конце
 * тиков сервера. Выход игрока ({@code remove}), {@code /save-all} и остановка сохраняют игроков сразу по ванили.
 */
@Mixin(PlayerList.class)
public abstract class AutosavePlayerListMixin implements SpreadSave.PlayerHost {
	@Shadow
	@Final
	private List<ServerPlayer> players;

	@Shadow
	protected abstract void save(ServerPlayer player);

	@Shadow
	public abstract @Nullable ServerPlayer getPlayer(UUID uuid);

	@Unique
	private @Nullable SpreadPlayers rozbThreads$spread;
	@Unique
	private int rozbThreads$spreadSaved;
	@Unique
	private boolean rozbThreads$paused;
	@Unique
	private long rozbThreads$pausedAt;

	@WrapMethod(method = "saveAll", require = 1)
	private void rozbThreads$spreadPlayers(Operation<Void> original) {
		if (SpreadSave.plannedPlayersNow()) {
			rozbThreads$startSpread();
			return;
		}
		original.call();
		if (rozbThreads$spread != null) {
			SpreadSave.playersSuperseded(rozbThreads$spread.remaining());
			rozbThreads$spread = null;
			rozbThreads$paused = false;
		}
	}

	@Unique
	private void rozbThreads$startSpread() {
		long now = Util.getNanos();
		SpreadPlayers s = rozbThreads$spread;
		if (s == null) {
			s = new SpreadPlayers(now, SpreadSave.durationNanos());
			rozbThreads$spreadSaved = 0;
			rozbThreads$paused = false;
		}
		int count = 0, added = 0;
		for (int i = 0, n = players.size(); i < n; i++) {
			count++;
			if (s.add(players.get(i).getUUID())) added++;
		}
		if (s.isEmpty()) {
			rozbThreads$spread = null;
			return;
		}
		rozbThreads$spread = s;
		SpreadSave.playersStarted(count, added, s.remaining());
	}

	@Override
	public void rozbThreads$spreadPlayersStep(MinecraftServer server, long nowNanos, long budgetEndNanos) {
		SpreadPlayers s = rozbThreads$spread;
		if (s == null) return;
		ServerLevel ov = server.overworld();
		boolean noSave = ov != null && ov.noSave();
		if (noSave) {
			if (!rozbThreads$paused) {
				rozbThreads$paused = true;
				rozbThreads$pausedAt = nowNanos;
				SpreadSave.playersPaused(s.remaining());
			}
			return;
		}
		if (rozbThreads$paused) {
			rozbThreads$paused = false;
			long pause = nowNanos - rozbThreads$pausedAt;
			s.pause(pause);
			SpreadSave.playersResumed(pause, s.remaining());
		}
		boolean overdue = s.overdue(nowNanos);
		int due = s.due(nowNanos);
		if (overdue) {
			int late = s.lateAt(nowNanos);
			if (late > 0) SpreadSave.playersLate(late, due);
		}
		for (int i = 0; i < due; i++) {
			if (!overdue && i > 0 && Util.getNanos() - budgetEndNanos >= 0) break;
			UUID id = s.poll();
			ServerPlayer p = getPlayer(id);
			if (p != null) {
				boolean offload = AsyncSave.beginSpreadPlayer();
				try {
					save(p);
				} finally {
					AsyncSave.endSpreadPlayer(offload);
				}
				rozbThreads$spreadSaved++;
			}
		}
		if (s.isEmpty()) {
			rozbThreads$spread = null;
			SpreadSave.playersFinished(s, rozbThreads$spreadSaved, Util.getNanos());
		}
	}
}
