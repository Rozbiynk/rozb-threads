package pw.rozb.mc.threads.vmpfix;

import com.ishland.c2me.rewrites.chunksystem.common.TheChunkSystem;
import com.ishland.c2me.rewrites.chunksystem.common.ducks.IChunkSystemAccess;
import net.minecraft.server.level.ChunkMap;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Исправление {@code fixes.vmpTicketLevels}: связка VMP + C2ME на {@code DistanceManager.tickTickets}.
 *
 * <p>VMP сравнивает новый уровень тикета с {@code holder == null ? ChunkLevel.MAX_LEVEL + 1 : holder.getTicketLevel()}
 * и пропускает неизменённые записи. C2ME подменяет {@code getChunk} на {@code null} и {@code MAX_LEVEL} на
 * {@code Integer.MAX_VALUE - 1}, поэтому проверка никогда не срабатывает и каждая запись уходит в
 * {@code TheChunkSystem.vanillaIf$setLevel} (блокировка {@code managedTickets}, обновление карты, аллокация
 * {@code ChunkPos}). Здесь этот вызов-заглушка переписывается на {@link #previousLevel}, который читает реальный
 * управляемый уровень из C2ME ({@code vanillaIf$getManagedLevel}).
 */
public final class VmpTicketLevels {
	public static final String DISTANCE_MANAGER = "net/minecraft/server/level/DistanceManager";
	public static final String TICK_TICKETS = "tickTickets";
	public static final String TICK_TICKETS_DESC =
		"(Lnet/minecraft/server/level/LoadingChunkTracker;ILnet/minecraft/server/level/ChunkMap;)I";
	static final String HELPER_OWNER = "pw/rozb/mc/threads/vmpfix/VmpTicketLevels";
	static final String HELPER_NAME = "previousLevel";
	static final String HELPER_DESC = "(Lnet/minecraft/server/level/ChunkMap;JI)I";
	static final String C2ME_SYSTEM_OWNER = "com/ishland/c2me/rewrites/chunksystem/common/TheChunkSystem";
	static final String C2ME_GET_MANAGED = "vanillaIf$getManagedLevel";
	static final int SENTINEL_LEVEL = Integer.MAX_VALUE - 1;
	static final int CHUNK_MAP_SLOT = 3;

	public enum Status {
		APPLIED,
		ALREADY_FIXED,
		NOT_FOUND
	}

	public record RewriteResult(Status status, String detail) {
	}

	private VmpTicketLevels() {
	}

	/**
	 * Возвращает {@code managedLevel - 1} (VMP сразу прибавит {@code 1}), чтобы неизменённые тикеты отсекались
	 * сравнением {@code newLevel == oldLevel} в VMP. Если {@code ChunkMap} не управляется C2ME — возвращает прежнюю
	 * заглушку {@code Integer.MAX_VALUE - 1}.
	 */
	public static int previousLevel(ChunkMap chunkMap, long pos, int newLevel) {
		if (chunkMap instanceof IChunkSystemAccess access) {
			TheChunkSystem sys = access.c2me$getTheChunkSystem();
			if (sys != null) {
				int managed = sys.vanillaIf$getManagedLevel(pos);
				VmpFixes.ticketChecked(managed == newLevel);
				return managed - 1;
			}
		}
		return SENTINEL_LEVEL;
	}

	/**
	 * Переписывает C2ME-заглушку {@code fakeLevel() -> Integer.MAX_VALUE - 1} внутри VMP-метода
	 * {@code DistanceManager.tickTickets} на вызов {@link #previousLevel(ChunkMap, long, int)}.
	 * Чистый ASM: безопасно вызывать в юнит-тестах на синтетических {@link ClassNode}.
	 */
	public static RewriteResult rewrite(ClassNode cls) {
		MethodNode tickTickets = findTickTickets(cls);
		if (tickTickets == null) {
			return new RewriteResult(Status.NOT_FOUND, "в DistanceManager нет tickTickets(LoadingChunkTracker, int, ChunkMap)");
		}
		int posSlot = findStoredSlotAfterCall(tickTickets, "firstLongKey", "()J", Opcodes.LSTORE);
		int levelSlot = findStoredSlotAfterCall(tickTickets, "removeFirstInt", "()I", Opcodes.ISTORE);
		if (posSlot < 0 || levelSlot < 0) {
			return new RewriteResult(Status.NOT_FOUND,
				"в tickTickets не найдены локальные переменные pos/level (pos=" + posSlot + ", level=" + levelSlot + ")");
		}

		for (AbstractInsnNode insn = tickTickets.instructions.getFirst(); insn != null; insn = insn.getNext()) {
			if (!(insn instanceof MethodInsnNode call)) continue;
			// проверяем только вызовы перед ICONST_1; IADD (вычисление MAX_LEVEL + 1)
			AbstractInsnNode n1 = nextReal(call.getNext());
			AbstractInsnNode n2 = n1 == null ? null : nextReal(n1.getNext());
			if (n1 == null || n1.getOpcode() != Opcodes.ICONST_1 || n2 == null || n2.getOpcode() != Opcodes.IADD) {
				continue;
			}
			// уже наш обработчик или свежий апстрим C2ME с vanillaIf$getManagedLevel
			if (HELPER_OWNER.equals(call.owner) && HELPER_NAME.equals(call.name)) {
				return new RewriteResult(Status.ALREADY_FIXED, "уже переписан на VmpTicketLevels.previousLevel");
			}
			if (!"()I".equals(call.desc) && !call.name.contains("previousTicketLevel")) continue;
			if (cls.name.equals(call.owner)) {
				MethodNode target = findMethod(cls, call.name, call.desc);
				if (target != null && callsManagedLevel(target)) {
					return new RewriteResult(Status.ALREADY_FIXED,
						"апстрим C2ME уже использует vanillaIf$getManagedLevel в " + call.name);
				}
				if (target != null && "()I".equals(call.desc) && isSentinelMethod(target)) {
					AbstractInsnNode loadThis = null;
					if (call.getOpcode() != Opcodes.INVOKESTATIC) {
						AbstractInsnNode prev = prevReal(call.getPrevious());
						if (prev instanceof VarInsnNode v && v.getOpcode() == Opcodes.ALOAD && v.var == 0) {
							loadThis = prev;
						} else {
							return new RewriteResult(Status.NOT_FOUND,
								"неожиданный получатель вызова " + call.name + " перед +1 в tickTickets");
						}
					}
					InsnList replacement = new InsnList();
					replacement.add(new VarInsnNode(Opcodes.ALOAD, CHUNK_MAP_SLOT));
					replacement.add(new VarInsnNode(Opcodes.LLOAD, posSlot));
					replacement.add(new VarInsnNode(Opcodes.ILOAD, levelSlot));
					replacement.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HELPER_OWNER, HELPER_NAME, HELPER_DESC, false));
					tickTickets.instructions.insertBefore(call, replacement);
					if (loadThis != null) tickTickets.instructions.remove(loadThis);
					tickTickets.instructions.remove(call);
					tickTickets.maxStack = Math.max(tickTickets.maxStack, 6);
					return new RewriteResult(Status.APPLIED,
						"переписан " + call.name + " (pos=" + posSlot + ", level=" + levelSlot + ")");
				}
			}
		}
		return new RewriteResult(Status.NOT_FOUND, "в tickTickets не найдена заглушка C2ME (ldc 2147483646; ireturn)");
	}

	private static boolean callsManagedLevel(MethodNode method) {
		for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
			if (insn instanceof MethodInsnNode c
				&& C2ME_SYSTEM_OWNER.equals(c.owner)
				&& C2ME_GET_MANAGED.equals(c.name)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isSentinelMethod(MethodNode method) {
		List<AbstractInsnNode> real = new ArrayList<>(3);
		for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
			if (!isSkippable(insn)) {
				real.add(insn);
				if (real.size() > 2) return false;
			}
		}
		if (real.size() != 2) return false;
		if (real.get(1).getOpcode() != Opcodes.IRETURN) return false;
		return real.get(0) instanceof LdcInsnNode ldc
			&& ldc.cst instanceof Integer value
			&& value == SENTINEL_LEVEL;
	}

	private static int findStoredSlotAfterCall(MethodNode method, String callName, String callDesc, int storeOpcode) {
		for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
			if (insn instanceof MethodInsnNode call && callName.equals(call.name) && callDesc.equals(call.desc)) {
				AbstractInsnNode next = nextReal(call.getNext());
				if (next instanceof VarInsnNode var && var.getOpcode() == storeOpcode) {
					return var.var;
				}
			}
		}
		return -1;
	}

	private static MethodNode findTickTickets(ClassNode cls) {
		for (MethodNode m : cls.methods) {
			if (!TICK_TICKETS_DESC.equals(m.desc)) continue;
			if (TICK_TICKETS.equals(m.name) || m.name.endsWith("$vmp$" + TICK_TICKETS) || m.name.endsWith("$" + TICK_TICKETS)) {
				return m;
			}
		}
		return null;
	}

	private static MethodNode findMethod(ClassNode cls, String name, String desc) {
		for (MethodNode m : cls.methods) {
			if (name.equals(m.name) && desc.equals(m.desc)) return m;
		}
		return null;
	}

	private static boolean isSkippable(AbstractInsnNode insn) {
		return insn instanceof LabelNode || insn instanceof LineNumberNode || insn instanceof FrameNode;
	}

	private static AbstractInsnNode nextReal(AbstractInsnNode insn) {
		while (insn != null && isSkippable(insn)) insn = insn.getNext();
		return insn;
	}

	private static AbstractInsnNode prevReal(AbstractInsnNode insn) {
		while (insn != null && isSkippable(insn)) insn = insn.getPrevious();
		return insn;
	}
}
