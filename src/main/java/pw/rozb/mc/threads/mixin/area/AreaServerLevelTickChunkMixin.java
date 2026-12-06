package pw.rozb.mc.threads.mixin.area;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import pw.rozb.mc.threads.area.AreaPhase;
import pw.rozb.mc.threads.area.AreaTickMask;

/**
 * Пропуск нетикающих секций в {@code ServerLevel.tickChunk} по битовой маске {@link AreaTickMask}.
 * Убирает 16–20 промахов кэша L3 на пустых и каменных {@code LevelChunkSection} каждого чанка за тик,
 * оставляя тело цикла и оптимизации Lithium внутри тикающих секций полностью нетронутыми.
 *
 * <p>Маска и счётчик секции передаются через примитивные поля {@link AreaPhase.Worker} без {@code @Local},
 * чтобы MixinExtras не создавал обёртки {@code LocalRefImpl}/{@code LocalIntRefImpl} внутри цикла.
 */
@Mixin(value = ServerLevel.class, priority = 900)
public abstract class AreaServerLevelTickChunkMixin {
	@Unique
	private static final LevelChunkSection[] ROZB_EMPTY_SECTIONS = new LevelChunkSection[0];

	@Redirect(method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/LevelChunk;getSections()[Lnet/minecraft/world/level/chunk/LevelChunkSection;"),
		require = 0)
	private LevelChunkSection[] rozbThreads$skipQuietChunk(LevelChunk chunk) {
		LevelChunkSection[] secs = chunk.getSections();
		if (secs.length <= 63 && chunk instanceof AreaTickMask tm) {
			long mask = tm.rozbThreads$tickMask();
			if (mask == AreaTickMask.READY) return ROZB_EMPTY_SECTIONS;
			if (Thread.currentThread() instanceof AreaPhase.Worker w) {
				w.tickMask = mask;
				w.tickSectionIdx = 0;
			}
		} else if (Thread.currentThread() instanceof AreaPhase.Worker w) {
			w.tickMask = 0L;
		}
		return secs;
	}

	@Redirect(method = "tickChunk(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
		at = @At(value = "INVOKE",
			target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;isRandomlyTicking()Z"),
		require = 0)
	private boolean rozbThreads$sectionTickingFromMask(LevelChunkSection section) {
		if (Thread.currentThread() instanceof AreaPhase.Worker w) {
			long mask = w.tickMask;
			if (mask != 0L) {
				int idx = w.tickSectionIdx++;
				if (idx < 63) return (mask & (1L << idx)) != 0L;
			}
		}
		return section.isRandomlyTicking();
	}
}
