package pw.rozb.mc.threads;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForeignMixinObserverTest {
	@AfterEach
	void cleanup() {
		ForeignMixinObserver.resetForTest();
		ForeignMixinGuards.resetForTest();
		MixinMarks.clear();
	}

	private static AnnotationNode mixinMerged(String mixinName) {
		AnnotationNode ann = new AnnotationNode("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;");
		ann.visit("mixin", mixinName);
		return ann;
	}

	private static MethodNode method(int access, String name, String desc, AnnotationNode... anns) {
		MethodNode m = new MethodNode(access, name, desc, null, null);
		if (anns.length > 0) m.visibleAnnotations = List.of(anns);
		return m;
	}

	@Test
	void detectsOverwriteInjectWrapAndLambdaAndIgnoresOwnMixins() {
		ClassNode before = new ClassNode();
		before.name = "net/minecraft/example/Target";
		before.interfaces.add("java/lang/Runnable");
		before.fields.add(new FieldNode(Opcodes.ACC_PRIVATE, "secret", "I", null, null));
		before.methods.add(method(Opcodes.ACC_PUBLIC, "overwritten", "()V"));
		before.methods.add(method(Opcodes.ACC_PUBLIC, "injected", "()V"));
		before.methods.add(method(Opcodes.ACC_PUBLIC, "wrapped", "()V"));
		before.methods.add(method(Opcodes.ACC_PUBLIC, "viaLambda", "()V"));
		before.methods.add(method(Opcodes.ACC_PUBLIC, "ownOnly", "()V"));
		ForeignMixinObserver.Original snap = ForeignMixinObserver.snapshot(before);

		ClassNode after = new ClassNode();
		after.name = before.name;
		after.interfaces.addAll(before.interfaces);
		after.fields.add(new FieldNode(Opcodes.ACC_PUBLIC, "secret", "I", null, null));

		// Replaced method (@MixinMerged on original key)
		after.methods.add(method(Opcodes.ACC_PUBLIC, "overwritten", "()V",
			mixinMerged("com.example.mod.OverwriteMixin")));

		// @Inject handler called directly from original method
		MethodNode injTarget = method(Opcodes.ACC_PUBLIC, "injected", "()V");
		injTarget.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, after.name, "handler$inj", "()V", false));
		injTarget.instructions.add(new InsnNode(Opcodes.RETURN));
		after.methods.add(injTarget);
		after.methods.add(method(Opcodes.ACC_PRIVATE, "handler$inj", "()V",
			mixinMerged("com.example.mod.InjectMixin")));

		// MixinExtras @WrapMethod: counted in changed, NOT in inside
		MethodNode wrapTarget = method(Opcodes.ACC_PUBLIC, "wrapped", "()V");
		wrapTarget.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, after.name, "wrapMethod$foo", "()V", false));
		wrapTarget.instructions.add(new InsnNode(Opcodes.RETURN));
		after.methods.add(wrapTarget);
		after.methods.add(method(Opcodes.ACC_PRIVATE, "wrapMethod$foo", "()V",
			mixinMerged("com.example.mod.WrapMixin")));

		// Lambda handle referencing merged foreign method
		MethodNode lambdaTarget = method(Opcodes.ACC_PUBLIC, "viaLambda", "()V");
		Handle bsm = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory", "()V", false);
		Handle targetHandle = new Handle(Opcodes.H_INVOKESPECIAL, after.name, "handler$lam", "()V", false);
		lambdaTarget.instructions.add(new InvokeDynamicInsnNode("run", "()Ljava/lang/Runnable;", bsm,
			Type.getType("()V"), targetHandle, Type.getType("()V")));
		lambdaTarget.instructions.add(new InsnNode(Opcodes.RETURN));
		after.methods.add(lambdaTarget);
		after.methods.add(method(Opcodes.ACC_PRIVATE, "handler$lam", "()V",
			mixinMerged("com.example.mod.LambdaMixin")));

		// Our own mixin must be ignored completely
		MethodNode ownTarget = method(Opcodes.ACC_PUBLIC, "ownOnly", "()V");
		ownTarget.instructions.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, after.name, "rozbThreads$own", "()V", false));
		after.methods.add(ownTarget);
		after.methods.add(method(Opcodes.ACC_PRIVATE, "rozbThreads$own", "()V",
			mixinMerged("pw.rozb.mc.threads.mixin.OwnMixin")));

		// Added accessor method
		after.methods.add(method(Opcodes.ACC_PUBLIC, "getSecret", "()I",
			mixinMerged("com.example.mod.AccessMixin")));

		ForeignMixinObserver.Observed obs = ForeignMixinObserver.analyze(snap, after);
		assertFalse(obs.isEmpty());
		assertEquals(Set.of("overwritten()V"), obs.replaced());
		assertEquals(Set.of("secretI"), obs.widenedFields());
		assertEquals(Set.of("java.lang.Runnable"), obs.originalInterfaces());

		assertEquals(Set.of("overwritten"), obs.changed().get("com.example.mod.OverwriteMixin"));
		assertEquals(Set.of("overwritten"), obs.inside().get("com.example.mod.OverwriteMixin"));

		assertEquals(Set.of("injected"), obs.changed().get("com.example.mod.InjectMixin"));
		assertEquals(Set.of("injected"), obs.inside().get("com.example.mod.InjectMixin"));

		assertEquals(Set.of("wrapped"), obs.changed().get("com.example.mod.WrapMixin"));
		assertFalse(obs.inside().containsKey("com.example.mod.WrapMixin"));

		assertEquals(Set.of("viaLambda"), obs.changed().get("com.example.mod.LambdaMixin"));
		assertEquals(Set.of("viaLambda"), obs.inside().get("com.example.mod.LambdaMixin"));

		assertFalse(obs.changed().containsKey("pw.rozb.mc.threads.mixin.OwnMixin"));
		assertEquals(Set.of("getSecret()I"), obs.addedMethods().get("com.example.mod.AccessMixin"));
	}

	@Test
	void guardsRespectTrustedPrefixesPerMethod() {
		ForeignMixinObserver.Observed brainObs = new ForeignMixinObserver.Observed(
			java.util.Map.of(
				"net.caffeinemc.mods.lithium.mixin.ai.BrainMixin", Set.of("startEachNonRunningBehavior"),
				"com.unknown.mod.BadBrainMixin", Set.of("tickEachRunningBehavior")
			),
			java.util.Map.of(),
			Set.of(),
			java.util.Map.of(),
			Set.of(),
			Set.of()
		);
		ForeignMixinObserver.putForTest("net.minecraft.world.entity.ai.Brain", brainObs);

		assertEquals(List.of("com.unknown.mod.BadBrainMixin"),
			ForeignMixinGuards.untrustedMixins("net.minecraft.world.entity.ai.Brain",
				ForeignMixinGuards.TRUSTED_PREFIXES, "startEachNonRunningBehavior", "tickEachRunningBehavior"));
		assertFalse(ForeignMixinGuards.brainFastPathSafe());
		assertTrue(MixinMarks.notApplied().stream().anyMatch(s -> s.contains("com.unknown.mod.BadBrainMixin")));

		// levelChunkBypassSafe trusts C2ME on Level#getChunk
		ForeignMixinObserver.Observed levelObs = new ForeignMixinObserver.Observed(
			java.util.Map.of("com.ishland.c2me.mixin.LevelMixin", Set.of("getChunk")),
			java.util.Map.of(),
			Set.of(),
			java.util.Map.of(),
			Set.of(),
			Set.of()
		);
		ForeignMixinObserver.putForTest("net.minecraft.world.level.Level", levelObs);
		assertTrue(ForeignMixinGuards.levelChunkBypassSafe());
	}
}
