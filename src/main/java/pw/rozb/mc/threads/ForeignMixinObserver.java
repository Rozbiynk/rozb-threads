package pw.rozb.mc.threads;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;
import org.spongepowered.asm.mixin.transformer.ext.ITargetClassContext;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.spongepowered.asm.util.Annotations;
import pw.rozb.mc.threads.vmpfix.VmpFixes;
import pw.rozb.mc.threads.vmpfix.VmpTicketLevels;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Наблюдатель чужих миксинов после полного применения Mixin (идея: {@code MixinObserver} / {@code OverwrittenTargets}
 * из ветки производительности C2ME FurryMileon, переписано с нуля для деобфусцированного Minecraft 26.2/26.3).
 *
 * <p>В {@link #preApply} снимается исходное состояние класса (методы, интерфейсы, непубличные поля) и
 * снимаются наши необязательные миксины-ускорения, если чужой мод целиком переписал ({@code @Overwrite} или
 * одноимённый метод без аннотаций) тот же метод. В {@link #postApply} строится обратный граф вызовов от
 * {@code @MixinMerged}-методов чужих модов (включая лямбды), чтобы знать, какие исходные методы реально тронул
 * каждый чужой миксин.
 */
public final class ForeignMixinObserver implements IExtension {
	private static final Logger LOG = LoggerFactory.getLogger("rozb-threads");
	static final String OUR_PREFIX = "pw.rozb.mc.threads.";
	private static final String WRAP_METHOD_DESC = "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;";

	/** Необязательные миксины-ускорения, которые можно безопасно пропустить при чужом {@code @Overwrite}. */
	// AreaCarpetMobCapMixin здесь нет: он намеренно ставится с priority=1100 поверх @Overwrite от VMP (priority=1050)
	static final Set<String> SHORTCUT_MIXINS = Set.of(
		"pw.rozb.mc.threads.mixin.area.AreaBrainMixin",
		"pw.rozb.mc.threads.mixin.area.AreaLevelChunkMixin",
		"pw.rozb.mc.threads.mixin.area.AreaSpawnMixin",
		"pw.rozb.mc.threads.mixin.area.AreaGoalSelectorMixin"
	);

	/**
	 * Итог анализа класса после всех миксинов.
	 *
	 * @param changed            чужой миксин -> имена исходных методов, которые выполняют его код
	 * @param inside             чужой миксин -> подмножество, где изменено само тело метода (не только {@code @WrapMethod})
	 * @param replaced           {@code name + desc} исходных методов, замещённых чужим миксином
	 * @param addedMethods       чужой миксин -> {@code name + desc} методов, добавленных им в класс
	 * @param widenedFields      {@code name + desc} исходных непубличных полей, ставших {@code public}
	 * @param originalInterfaces исходные интерфейсы класса (с точками)
	 */
	public record Observed(
		Map<String, Set<String>> changed,
		Map<String, Set<String>> inside,
		Set<String> replaced,
		Map<String, Set<String>> addedMethods,
		Set<String> widenedFields,
		Set<String> originalInterfaces
	) {
		public boolean isEmpty() {
			return changed.isEmpty() && replaced.isEmpty() && addedMethods.isEmpty() && widenedFields.isEmpty();
		}
	}

	/** Снимок класса до применения миксинов. */
	public record Original(
		Map<String, Boolean> synthetic,
		List<String> interfaces,
		Map<String, Integer> nonPublicFields
	) {
	}

	private record Reached(String method, boolean wrapped) {
	}

	private record Replacement(String method, String desc, String mixin) {
	}

	private static final Map<String, Observed> OBSERVED = new ConcurrentHashMap<>();
	private static volatile boolean installed;
	private static volatile boolean installFailed;
	private static volatile boolean overwriteCheckWarned;

	private final Map<String, Original> pending = new ConcurrentHashMap<>();

	private ForeignMixinObserver() {
	}

	/** Установить расширение при загрузке миксинов (до загрузки целевых классов). Безопасно вызывать повторно. */
	public static synchronized void install() {
		if (installed || installFailed) return;
		try {
			Object active = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
			if (active instanceof IMixinTransformer transformer && transformer.getExtensions() instanceof Extensions extensions) {
				extensions.add(new ForeignMixinObserver());
				installed = true;
			} else {
				installFailed = true;
				LOG.warn("Наблюдатель чужих миксинов не установлен: неожиданный трансформер Mixin ({})",
					active == null ? "null" : active.getClass().getName());
			}
		} catch (Throwable t) {
			installFailed = true;
			LOG.warn("Наблюдатель чужих миксинов не установлен ({}); проверки чужих миксинов выключены", t.toString());
		}
	}

	public static boolean installed() {
		return installed;
	}

	public static Observed get(Class<?> type) {
		return type == null ? null : OBSERVED.get(type.getName());
	}

	public static Observed get(String binaryClassName) {
		return binaryClassName == null ? null : OBSERVED.get(binaryClassName);
	}

	/** Все зафиксированные классы с изменениями чужих миксинов (только чтение). */
	static Map<String, Observed> all() {
		return Collections.unmodifiableMap(OBSERVED);
	}

	static void putForTest(String binaryClassName, Observed observed) {
		if (observed == null) OBSERVED.remove(binaryClassName);
		else OBSERVED.put(binaryClassName, observed);
	}

	static void resetForTest() {
		OBSERVED.clear();
		installed = false;
		installFailed = false;
		overwriteCheckWarned = false;
	}

	@Override
	public boolean checkActive(MixinEnvironment environment) {
		return true;
	}

	@Override
	public void preApply(ITargetClassContext context) {
		try {
			ClassNode node = context.getClassNode();
			pending.put(node.name, snapshot(node));
			leaveOutOverwrittenShortcuts(context);
		} catch (Throwable t) {
			LOG.warn("Наблюдатель чужих миксинов: ошибка в preApply для {}: {}",
				context.getClassNode().name, t.toString());
		}
	}

	@Override
	public void postApply(ITargetClassContext context) {
		try {
			ClassNode node = context.getClassNode();
			// Запасной проход для vmpTicketLevels: если MixinSquared применил редирект C2ME после IMixinConfigPlugin.postApply
			if (VmpTicketLevels.DISTANCE_MANAGER.equals(node.name)
					&& VmpFixes.ticketLevelsOn()
					&& VmpFixes.ticketLevelsMark() == VmpFixes.Mark.PENDING) {
				VmpTicketLevels.RewriteResult rw = VmpTicketLevels.rewrite(node);
				if (rw.status() == VmpTicketLevels.Status.APPLIED) {
					VmpFixes.ticketLevelsApplied(VmpFixes.Mark.APPLIED, rw.detail());
					ThreadsLog.detail(LOG, "Исправление vmpTicketLevels (после MixinSquared): {}", rw.detail());
				} else if (rw.status() == VmpTicketLevels.Status.ALREADY_FIXED) {
					VmpFixes.ticketLevelsApplied(VmpFixes.Mark.ABSENT, rw.detail());
					ThreadsLog.detail(LOG, "Исправление vmpTicketLevels не нужно: {}", rw.detail());
				}
			}
			Original before = pending.remove(node.name);
			if (before == null) return;
			Observed obs = analyze(before, node);
			if (!obs.isEmpty()) {
				OBSERVED.put(node.name.replace('/', '.'), obs);
			}
		} catch (Throwable t) {
			LOG.warn("Наблюдатель чужих миксинов: ошибка в postApply для {}: {}",
				context.getClassNode().name, t.toString());
		}
	}

	@Override
	public void export(MixinEnvironment env, String name, boolean force, ClassNode classNode) {
	}

	/** Снимок методов, интерфейсов и непубличных полей класса до применения миксинов. */
	public static Original snapshot(ClassNode node) {
		Map<String, Boolean> methods = new HashMap<>(node.methods.size() * 2);
		for (MethodNode m : node.methods) {
			methods.put(m.name + m.desc, (m.access & Opcodes.ACC_SYNTHETIC) != 0);
		}
		Map<String, Integer> nonPublic = new HashMap<>();
		for (FieldNode f : node.fields) {
			if ((f.access & Opcodes.ACC_PUBLIC) == 0) {
				nonPublic.put(f.name + f.desc, f.access);
			}
		}
		return new Original(methods, List.copyOf(node.interfaces), nonPublic);
	}

	/**
	 * Сравнение класса до и после применения миксинов. Свои миксины ({@value #OUR_PREFIX}) не учитываются.
	 */
	public static Observed analyze(Original before, ClassNode after) {
		Map<String, String> foreignMerged = new HashMap<>();
		Map<String, Set<String>> addedMethods = new HashMap<>();
		for (MethodNode method : after.methods) {
			AnnotationNode annotation = Annotations.getVisible(method, MixinMerged.class);
			if (annotation == null) continue;
			Object rawMixin = Annotations.getValue(annotation, "mixin");
			if (!(rawMixin instanceof String mixin) || mixin.startsWith(OUR_PREFIX)) continue;
			String key = method.name + method.desc;
			foreignMerged.put(key, mixin);
			if (!before.synthetic().containsKey(key)) {
				addedMethods.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(key);
			}
		}

		Set<String> widenedFields = new TreeSet<>();
		for (FieldNode field : after.fields) {
			String key = field.name + field.desc;
			Integer oldAccess = before.nonPublicFields().get(key);
			if (oldAccess != null && (field.access & Opcodes.ACC_PUBLIC) != 0) {
				widenedFields.add(key);
			}
		}

		Set<String> originalInterfaces = new HashSet<>(before.interfaces().size() * 2);
		for (String iface : before.interfaces()) originalInterfaces.add(iface.replace('/', '.'));

		if (foreignMerged.isEmpty()) {
			return new Observed(Map.of(), Map.of(), Set.of(), addedMethods, widenedFields, originalInterfaces);
		}

		Map<String, List<MethodNode>> callers = callers(after, foreignMerged.keySet(), before.synthetic());
		Map<String, Set<String>> changed = new HashMap<>();
		Map<String, Set<String>> inside = new HashMap<>();
		Set<String> replaced = new TreeSet<>();

		for (MethodNode method : after.methods) {
			String key = method.name + method.desc;
			String mixin = foreignMerged.get(key);
			if (mixin == null) continue;
			Boolean synthetic = before.synthetic().get(key);
			if (synthetic != null || Annotations.getVisible(method, Overwrite.class) != null) {
				replaced.add(key);
				changed.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(method.name);
				inside.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(method.name);
				if (synthetic == null || !synthetic) continue;
			}
			addCallers(new Reached(key, isWrapper(method.name)), mixin, callers, before.synthetic(), changed, inside);
		}

		return new Observed(changed, inside, replaced, addedMethods, widenedFields, originalInterfaces);
	}

	private static Map<String, List<MethodNode>> callers(ClassNode node, Set<String> merged,
			Map<String, Boolean> original) {
		Map<String, List<MethodNode>> callers = new HashMap<>();
		for (MethodNode method : node.methods) {
			for (AbstractInsnNode insn : method.instructions) {
				if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
					addCaller(callers, call.name + call.desc, method, merged, original);
				} else if (insn instanceof InvokeDynamicInsnNode dynamic && dynamic.bsmArgs != null) {
					for (Object arg : dynamic.bsmArgs) {
						if (arg instanceof Handle handle && handle.getOwner().equals(node.name)) {
							addCaller(callers, handle.getName() + handle.getDesc(), method, merged, original);
						}
					}
				}
			}
		}
		return callers;
	}

	private static void addCaller(Map<String, List<MethodNode>> callers, String callee, MethodNode caller,
			Set<String> merged, Map<String, Boolean> original) {
		if (!merged.contains(callee) && Boolean.FALSE.equals(original.get(callee))) return;
		callers.computeIfAbsent(callee, _ -> new ArrayList<>(1)).add(caller);
	}

	private static boolean isWrapper(String name) {
		return name.startsWith("wrapMethod$");
	}

	private static void addCallers(Reached start, String mixin, Map<String, List<MethodNode>> callers,
			Map<String, Boolean> original, Map<String, Set<String>> changed, Map<String, Set<String>> inside) {
		List<Reached> queue = new ArrayList<>();
		Set<Reached> seen = new HashSet<>();
		queue.add(start);
		seen.add(start);
		while (!queue.isEmpty()) {
			Reached callee = queue.removeLast();
			for (MethodNode caller : callers.getOrDefault(callee.method(), List.of())) {
				String key = caller.name + caller.desc;
				Reached reached = new Reached(key, callee.wrapped() || isWrapper(caller.name));
				if (!seen.add(reached)) continue;
				changed.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(caller.name);
				if (!reached.wrapped()) inside.computeIfAbsent(mixin, _ -> new TreeSet<>()).add(caller.name);
				Boolean synthetic = original.get(key);
				if (synthetic == null || synthetic) queue.add(reached);
			}
		}
	}

	/** Перед применением миксинов: снять наши опциональные миксины-ускорения, если чужой миксин переписал их цель. */
	private static void leaveOutOverwrittenShortcuts(ITargetClassContext context) {
		Set<IMixinInfo> mixins = targetMixins(context);
		if (mixins == null) return;
		boolean hasShortcut = false;
		for (IMixinInfo info : mixins) {
			if (SHORTCUT_MIXINS.contains(info.getClassName())) {
				hasShortcut = true;
				break;
			}
		}
		if (!hasShortcut) return;

		ClassNode target = context.getClassNode();
		List<Replacement> replaced = new ArrayList<>(0);
		for (IMixinInfo info : mixins) {
			String name = info.getClassName();
			if (name.startsWith(OUR_PREFIX)) continue;
			ClassNode mixinNode;
			try {
				mixinNode = info.getClassNode(ClassReader.SKIP_CODE);
			} catch (RuntimeException e) {
				continue;
			}
			for (MethodNode method : mixinNode.methods) {
				if (overwrites(method, target)) {
					replaced.add(new Replacement(method.name, method.desc, name));
				}
			}
		}
		if (replaced.isEmpty()) return;

		for (Iterator<IMixinInfo> it = mixins.iterator(); it.hasNext(); ) {
			IMixinInfo info = it.next();
			if (!SHORTCUT_MIXINS.contains(info.getClassName())) continue;
			ClassNode node;
			try {
				node = info.getClassNode(ClassReader.SKIP_CODE);
			} catch (RuntimeException e) {
				continue;
			}
			if (!node.interfaces.isEmpty()) continue;
			Replacement hit = injectsInto(node, replaced);
			if (hit == null) continue;
			it.remove();
			String shortTarget = target.name.substring(target.name.lastIndexOf('/') + 1);
			String shortMixin = info.getClassName().substring(info.getClassName().lastIndexOf('.') + 1);
			String why = shortTarget + "#" + hit.method() + " переписан " + hit.mixin();
			MixinMarks.notApplied(shortMixin, why);
			LOG.warn("Ускорение {} пропущено: {} (используется реализация чужого мода)", shortMixin, why);
		}
	}

	@SuppressWarnings("unchecked")
	private static Set<IMixinInfo> targetMixins(ITargetClassContext context) {
		try {
			Field field = context.getClass().getDeclaredField("mixins");
			field.setAccessible(true);
			return (Set<IMixinInfo>) field.get(context);
		} catch (ReflectiveOperationException | RuntimeException e) {
			if (!overwriteCheckWarned) {
				overwriteCheckWarned = true;
				LOG.warn("Наблюдатель чужих миксинов: не удалось прочитать список миксинов цели ({}); проверка @Overwrite пропущена",
					e.toString());
			}
			return null;
		}
	}

	private static boolean overwrites(MethodNode method, ClassNode target) {
		if (Annotations.getVisible(method, Overwrite.class) != null) return true;
		if (method.name.startsWith("<")
				|| (method.access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE | Opcodes.ACC_ABSTRACT)) != 0) {
			return false;
		}
		if (method.visibleAnnotations != null) {
			for (AnnotationNode ann : method.visibleAnnotations) {
				if (ann.desc.startsWith("Lorg/spongepowered/") || ann.desc.startsWith("Lcom/llamalad7/")) {
					return false;
				}
			}
		}
		for (MethodNode original : target.methods) {
			if (original.name.equals(method.name) && original.desc.equals(method.desc)) return true;
		}
		return false;
	}

	private static Replacement injectsInto(ClassNode mixin, List<Replacement> replaced) {
		for (MethodNode handler : mixin.methods) {
			if (handler.visibleAnnotations == null) continue;
			for (AnnotationNode visible : handler.visibleAnnotations) {
				AnnotationNode ann = unwrap(visible);
				if (WRAP_METHOD_DESC.equals(ann.desc)) continue;
				if (!(Annotations.getValue(ann, "method") instanceof List<?> selectors)) continue;
				for (Object selector : selectors) {
					if (!(selector instanceof String sel)) continue;
					for (Replacement replacement : replaced) {
						if (selects(sel, replacement)) return replacement;
					}
				}
			}
		}
		return null;
	}

	private static AnnotationNode unwrap(AnnotationNode annotation) {
		return Annotations.getValue(annotation, "original") instanceof AnnotationNode orig ? orig : annotation;
	}

	private static boolean selects(String selector, Replacement replacement) {
		int paren = selector.indexOf('(');
		int owner = selector.lastIndexOf(';', paren < 0 ? selector.length() : paren);
		String member = selector.substring(owner + 1);
		return member.equals(replacement.method()) || member.equals(replacement.method() + replacement.desc());
	}
}
