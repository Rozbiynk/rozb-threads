package pw.rozb.mc.threads.tracker;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Отладочный вывод «кто кого видит» по {@code seenBy} всех трекеров ({@code /threads tracker dump <метка>}) — для
 * сверки одного и того же сценария с выключателем этапа и без. Работает через отражение, без миксинов этапа, поэтому
 * и при {@code stages.tracker = false}. Сущность записывается устойчивым ключом: игрок — по имени, остальные — тип и
 * позиция до сотых (в сценарии сверки — мобы без ИИ, их позиции воспроизводимы); номер сущности не пишется — он
 * разный от запуска к запуску.
 */
public final class TrackerDump {
	/** Итог: путь к файлу, игроков, пар. */
	public record Result(Path file, int players, long pairs) {
	}

	private TrackerDump() {
	}

	public static Result write(MinecraftServer server, Path dir, String label) throws IOException, ReflectiveOperationException {
		Field entityMapF = ChunkMap.class.getDeclaredField("entityMap");
		entityMapF.setAccessible(true);
		Field entityF = ChunkMap.TrackedEntity.class.getDeclaredField("entity");
		entityF.setAccessible(true);
		Field seenByF = ChunkMap.TrackedEntity.class.getDeclaredField("seenBy");
		seenByF.setAccessible(true);
		StringBuilder out = new StringBuilder();
		int players = 0;
		long pairs = 0;
		// миры — по имени: порядок getAllLevels от запуска к запуску разный, а файлы сравниваются побайтно
		List<ServerLevel> levels = new ArrayList<>();
		for (ServerLevel level : server.getAllLevels()) levels.add(level);
		levels.sort(java.util.Comparator.comparing(l -> l.dimension().identifier().toString()));
		for (ServerLevel level : levels) {
			Map<String, List<String>> seen = new TreeMap<>();
			for (ServerPlayer p : level.players()) seen.put(p.getScoreboardName(), new ArrayList<>());
			Map<?, ?> em = (Map<?, ?>) entityMapF.get(level.getChunkSource().chunkMap);
			for (Object t : em.values()) {
				Entity e = (Entity) entityF.get(t);
				@SuppressWarnings("unchecked")
				Set<ServerPlayerConnection> by = (Set<ServerPlayerConnection>) seenByF.get(t);
				for (ServerPlayerConnection c : by.toArray(new ServerPlayerConnection[0])) {
					ServerPlayer p = c.getPlayer();
					seen.computeIfAbsent(p == null ? "?" : p.getScoreboardName(), k -> new ArrayList<>()).add(key(e));
				}
			}
			out.append("# ").append(level.dimension().identifier()).append(", игроков ").append(seen.size()).append('\n');
			for (var e : seen.entrySet()) {
				Collections.sort(e.getValue());
				players++;
				pairs += e.getValue().size();
				out.append(e.getKey()).append(": ").append(e.getValue().size()).append('\n');
				for (String k : e.getValue()) out.append("  ").append(k).append('\n');
			}
		}
		Files.createDirectories(dir);
		Path f = dir.resolve("tracker-dump-" + label + ".txt");
		Files.writeString(f, out.toString(), StandardCharsets.UTF_8);
		return new Result(f, players, pairs);
	}

	static String key(Entity e) {
		if (e instanceof ServerPlayer p) return "player:" + p.getScoreboardName();
		Vec3 v = e.position();
		return EntityType.getKey(e.getType()).getPath() + String.format(Locale.ROOT, "@%.2f,%.2f,%.2f", v.x, v.y, v.z);
	}
}
