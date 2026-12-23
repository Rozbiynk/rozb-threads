package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import net.minecraft.resources.Identifier;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Правила одного поколения конфига. Только главный поток раскладки. */
final class EntityTypeRules<T> {
	private final Set<String> configured;
	private final MainReasons reasons;
	private final Function<T, Identifier> identifier;
	private final Reference2ObjectOpenHashMap<T, MainReasons.Slot> slots = new Reference2ObjectOpenHashMap<>();
	private static final MainReasons.Slot UNKNOWN = new MainReasons.Slot(null, "");

	EntityTypeRules(List<String> ids, MainReasons reasons, Function<T, Identifier> identifier) {
		this.configured = Set.copyOf(ids);
		this.reasons = reasons;
		this.identifier = identifier;
		// null — уже проверенный тип, которому разрешен тик в области.
		slots.defaultReturnValue(UNKNOWN);
	}

	MainReasons.Slot reason(T type) {
		MainReasons.Slot slot = slots.get(type);
		if (slot == UNKNOWN) {
			Identifier key = identifier.apply(type);
			String id = key.toString();
			slot = !"minecraft".equals(key.getNamespace()) ? reasons.slot(MainReasons.Kind.FOREIGN, id)
				: configured.contains(id) ? reasons.slot(MainReasons.Kind.CONFIG, id) : null;
			slots.put(type, slot);
		}
		return slot;
	}
}
