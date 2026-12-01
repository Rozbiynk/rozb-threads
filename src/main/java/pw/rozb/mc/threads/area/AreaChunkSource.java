package pw.rozb.mc.threads.area;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Путь чтения чанка потоком области, который {@code ServerChunkCache} получает от {@code AreaChunkCacheMixin}: тот же,
 * что его вставка в начало {@code getChunk}, но зовётся напрямую — мимо обёртки C2ME, которая оборачивает
 * {@code getChunk} целиком и стоит раньше нашей вставки (с ключом {@code areaChunkCache} так читает
 * {@code Level.getChunk}, {@code AreaLevelChunkMixin}).
 */
public interface AreaChunkSource {
	/** Чанк для потока области {@code w} (в работе области): кэш, проверка замка, holder, при {@code load} — загрузка. */
	ChunkAccess rozbThreads$areaChunk(AreaPhase.Worker w, int x, int z, ChunkStatus status, boolean load);
}
