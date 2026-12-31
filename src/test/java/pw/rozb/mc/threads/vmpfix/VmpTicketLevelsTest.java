package pw.rozb.mc.threads.vmpfix;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VmpTicketLevelsTest {
	private static ClassNode distanceManagerWithC2meFake(int fakeOpcode, int posSlot, int levelSlot) {
		ClassNode cn = new ClassNode();
		cn.name = VmpTicketLevels.DISTANCE_MANAGER;

		MethodNode fake = new MethodNode(Opcodes.ACC_PRIVATE, "redirect$z0$fakeLevel", "()I", null, null);
		fake.instructions.add(new LabelNode());
		fake.instructions.add(new LdcInsnNode(Integer.MAX_VALUE - 1));
		fake.instructions.add(new InsnNode(Opcodes.IRETURN));
		cn.methods.add(fake);

		MethodNode tick = new MethodNode(Opcodes.ACC_PUBLIC, VmpTicketLevels.TICK_TICKETS,
			VmpTicketLevels.TICK_TICKETS_DESC, null, null);
		tick.maxStack = 4;
		tick.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			"it/unimi/dsi/fastutil/longs/Long2IntLinkedOpenHashMap", "firstLongKey", "()J", false));
		tick.instructions.add(new LabelNode());
		tick.instructions.add(new VarInsnNode(Opcodes.LSTORE, posSlot));
		tick.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			"it/unimi/dsi/fastutil/longs/Long2IntLinkedOpenHashMap", "removeFirstInt", "()I", false));
		tick.instructions.add(new LineNumberNode(42, new LabelNode()));
		tick.instructions.add(new VarInsnNode(Opcodes.ISTORE, levelSlot));
		if (fakeOpcode != Opcodes.INVOKESTATIC) {
			tick.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
		}
		tick.instructions.add(new MethodInsnNode(fakeOpcode, cn.name, fake.name, fake.desc, false));
		tick.instructions.add(new InsnNode(Opcodes.ICONST_1));
		tick.instructions.add(new InsnNode(Opcodes.IADD));
		tick.instructions.add(new InsnNode(Opcodes.IRETURN));
		cn.methods.add(tick);

		MethodNode other = new MethodNode(Opcodes.ACC_PUBLIC, "other", "()I", null, null);
		other.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
		other.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, cn.name, fake.name, fake.desc, false));
		other.instructions.add(new InsnNode(Opcodes.IRETURN));
		cn.methods.add(other);

		return cn;
	}

	@Test
	void rewritesVirtualFakeLevelWithDynamicSlots() {
		ClassNode cn = distanceManagerWithC2meFake(Opcodes.INVOKESPECIAL, 5, 7);
		VmpTicketLevels.RewriteResult res = VmpTicketLevels.rewrite(cn);
		assertEquals(VmpTicketLevels.Status.APPLIED, res.status(), res.detail());

		MethodNode tick = cn.methods.stream()
			.filter(m -> m.name.equals(VmpTicketLevels.TICK_TICKETS)).findFirst().orElseThrow();
		assertTrue(tick.maxStack >= 6);

		List<AbstractInsnNode> calls = new ArrayList<>();
		for (AbstractInsnNode i : tick.instructions) {
			if (i instanceof MethodInsnNode c && c.owner.equals(VmpTicketLevels.HELPER_OWNER)) calls.add(c);
		}
		assertEquals(1, calls.size());
		MethodInsnNode call = (MethodInsnNode) calls.getFirst();
		assertEquals(Opcodes.INVOKESTATIC, call.getOpcode());
		assertEquals(VmpTicketLevels.HELPER_NAME, call.name);
		assertEquals(VmpTicketLevels.HELPER_DESC, call.desc);

		VarInsnNode loadLevel = (VarInsnNode) call.getPrevious();
		VarInsnNode loadPos = (VarInsnNode) loadLevel.getPrevious();
		VarInsnNode loadChunkMap = (VarInsnNode) loadPos.getPrevious();
		assertEquals(Opcodes.ILOAD, loadLevel.getOpcode());
		assertEquals(7, loadLevel.var);
		assertEquals(Opcodes.LLOAD, loadPos.getOpcode());
		assertEquals(5, loadPos.var);
		assertEquals(Opcodes.ALOAD, loadChunkMap.getOpcode());
		assertEquals(3, loadChunkMap.var);

		// other method untouched
		MethodNode other = cn.methods.stream().filter(m -> m.name.equals("other")).findFirst().orElseThrow();
		boolean hasHelper = false;
		for (AbstractInsnNode i : other.instructions) {
			if (i instanceof MethodInsnNode c && c.owner.equals(VmpTicketLevels.HELPER_OWNER)) hasHelper = true;
		}
		assertFalse(hasHelper);

		// second pass detects already fixed
		assertEquals(VmpTicketLevels.Status.ALREADY_FIXED, VmpTicketLevels.rewrite(cn).status());
	}

	@Test
	void rewritesStaticFakeLevelWithDifferentSlots() {
		ClassNode cn = distanceManagerWithC2meFake(Opcodes.INVOKESTATIC, 9, 11);
		VmpTicketLevels.RewriteResult res = VmpTicketLevels.rewrite(cn);
		assertEquals(VmpTicketLevels.Status.APPLIED, res.status(), res.detail());
	}

	@Test
	void detectsUpstreamAlreadyUsingManagedLevel() {
		ClassNode cn = new ClassNode();
		cn.name = VmpTicketLevels.DISTANCE_MANAGER;

		MethodNode fixed = new MethodNode(Opcodes.ACC_PRIVATE, "redirect$c2me$previousTicketLevel", "()I", null, null);
		fixed.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			VmpTicketLevels.C2ME_SYSTEM_OWNER, VmpTicketLevels.C2ME_GET_MANAGED, "(J)I", false));
		fixed.instructions.add(new InsnNode(Opcodes.IRETURN));
		cn.methods.add(fixed);

		MethodNode tick = new MethodNode(Opcodes.ACC_PUBLIC, VmpTicketLevels.TICK_TICKETS,
			VmpTicketLevels.TICK_TICKETS_DESC, null, null);
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			"it/unimi/dsi/fastutil/longs/Long2IntLinkedOpenHashMap", "firstLongKey", "()J", false));
		tick.instructions.add(new VarInsnNode(Opcodes.LSTORE, 5));
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			"it/unimi/dsi/fastutil/longs/Long2IntLinkedOpenHashMap", "removeFirstInt", "()I", false));
		tick.instructions.add(new VarInsnNode(Opcodes.ISTORE, 7));
		tick.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, cn.name, fixed.name, fixed.desc, false));
		tick.instructions.add(new InsnNode(Opcodes.ICONST_1));
		tick.instructions.add(new InsnNode(Opcodes.IADD));
		tick.instructions.add(new InsnNode(Opcodes.IRETURN));
		cn.methods.add(tick);

		VmpTicketLevels.RewriteResult res = VmpTicketLevels.rewrite(cn);
		assertEquals(VmpTicketLevels.Status.ALREADY_FIXED, res.status(), res.detail());
	}

	@Test
	void rewritesMergedVmpTickTicketsMethodName() {
		ClassNode cn = distanceManagerWithC2meFake(Opcodes.INVOKEVIRTUAL, 5, 7);
		MethodNode tick = cn.methods.stream()
			.filter(m -> m.name.equals(VmpTicketLevels.TICK_TICKETS)).findFirst().orElseThrow();
		tick.name = "redirect$gie000$vmp$tickTickets";
		VmpTicketLevels.RewriteResult res = VmpTicketLevels.rewrite(cn);
		assertEquals(VmpTicketLevels.Status.APPLIED, res.status(), res.detail());
		assertEquals(VmpTicketLevels.Status.ALREADY_FIXED, VmpTicketLevels.rewrite(cn).status());
	}

	@Test
	void leavesVanillaUnchangedWhenNoC2meRedirect() {
		ClassNode cn = new ClassNode();
		cn.name = VmpTicketLevels.DISTANCE_MANAGER;

		MethodNode tick = new MethodNode(Opcodes.ACC_PUBLIC, VmpTicketLevels.TICK_TICKETS,
			VmpTicketLevels.TICK_TICKETS_DESC, null, null);
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			"it/unimi/dsi/fastutil/longs/Long2IntLinkedOpenHashMap", "firstLongKey", "()J", false));
		tick.instructions.add(new VarInsnNode(Opcodes.LSTORE, 5));
		tick.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL,
			"it/unimi/dsi/fastutil/longs/Long2IntLinkedOpenHashMap", "removeFirstInt", "()I", false));
		tick.instructions.add(new VarInsnNode(Opcodes.ISTORE, 7));
		tick.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, "net/minecraft/server/level/ChunkLevel", "MAX_LEVEL", "I"));
		tick.instructions.add(new InsnNode(Opcodes.ICONST_1));
		tick.instructions.add(new InsnNode(Opcodes.IADD));
		tick.instructions.add(new InsnNode(Opcodes.IRETURN));
		cn.methods.add(tick);

		assertEquals(VmpTicketLevels.Status.NOT_FOUND, VmpTicketLevels.rewrite(cn).status());
	}
}
