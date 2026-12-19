package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.config.TomlFile;
import org.tomlj.TomlTable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 练身器械表：功法目录里 block_work 写的处理器 ID → 练这一门要什么（主手拿某类物品、面前放某类方块，或正前方一级半格台阶）、
 * 不合要求时提示哪句话。改器械、加一门同类练法只改这张表和物品/方块标签，不动代码。
 */
public final class HumanDrillRules {
    public static final String FILE_NAME = "meridian-human-drills.toml";
    private static final String HELD_ITEM_TAG = "held_item_tag";
    private static final String BLOCK_IN_FRONT_TAG = "block_in_front_tag";
    private static final String STEP_IN_FRONT_TAG = "step_in_front_tag";
    private static final String REFUSAL_KEY = "refusal_key";
    private static final Set<String> KEYS = Set.of(HELD_ITEM_TAG, BLOCK_IN_FRONT_TAG, STEP_IN_FRONT_TAG, REFUSAL_KEY);
    private static HumanDrillRules configuredRules = defaults();
    private final Map<String, Drill> drills;

    /** 一门器械要求：主手物品标签、面前方块标签、正前方台阶方块标签三者恰有其一；台阶除了标签还查高度。 */
    public record Drill(Requirement requirement, String tag, String refusalKey) { }

    /** 要求的种类：主手拿着、面前放着、或正前方一级台阶。 */
    public enum Requirement { HELD_ITEM, BLOCK_IN_FRONT, STEP_IN_FRONT }

    private HumanDrillRules(Map<String, Drill> drills) {
        // 启动时固定，一次施放不会读到半更新的表。
        this.drills = Map.copyOf(drills);
    }

    public static HumanDrillRules defaults() {
        // 无 Minecraft 宿主的测试沿用随包默认表。
        return parse(TomlFile.resource(HumanDrillRules.class, "/" + FILE_NAME));
    }

    public static HumanDrillRules configured() {
        return configuredRules;
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置，损坏配置明确拒绝启动。
        configuredRules = TomlFile.load(file, HumanDrillRules.class, "/" + FILE_NAME, HumanDrillRules::parse);
    }

    public static HumanDrillRules parse(String text) {
        // [drills."处理器ID"] 每节恰写一种要求和一句提示键；ID、标签都要带命名空间，多写、少写、拼错都拒绝。
        TomlTable root = TomlFile.parse(text, FILE_NAME);
        TomlFile.checkKeys(root, Set.of("drills"), FILE_NAME, "");
        TomlTable table = TomlFile.table(root, "drills", FILE_NAME, "drills");
        var result = new HashMap<String, Drill>();
        for (String processorId : table.keySet()) {
            if (!(table.get(List.of(processorId)) instanceof TomlTable entry) || !namespaced(processorId)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_DRILL_RULES);
            }
            result.put(processorId, drill(entry, processorId));
        }
        return new HumanDrillRules(result);
    }

    private static Drill drill(TomlTable entry, String processorId) {
        // 三种要求只能写一种；提示键必须有，留给语言文件翻。
        TomlFile.checkKeys(entry, KEYS, FILE_NAME, "drills." + processorId + ".");
        var drills = new ArrayList<Drill>();
        String refusal = entry.getString(REFUSAL_KEY);
        addWritten(drills, Requirement.HELD_ITEM, entry.getString(HELD_ITEM_TAG), refusal);
        addWritten(drills, Requirement.BLOCK_IN_FRONT, entry.getString(BLOCK_IN_FRONT_TAG), refusal);
        addWritten(drills, Requirement.STEP_IN_FRONT, entry.getString(STEP_IN_FRONT_TAG), refusal);
        boolean refusalMissing = refusal == null || refusal.isBlank();
        if (drills.size() != 1 || refusalMissing || !namespaced(drills.getFirst().tag())) {
            throw HumanErrors.invalid(HumanErrors.INVALID_DRILL_RULES);
        }
        return drills.getFirst();
    }

    private static void addWritten(List<Drill> drills, Requirement requirement, String tag, String refusal) {
        // 表里写了这种要求才收下；收了几种由调用处数。
        if (tag != null) {
            drills.add(new Drill(requirement, tag, refusal));
        }
    }

    private static boolean namespaced(String id) {
        // namespace:path，两段都不空。
        int colon = id.indexOf(':');
        return colon > 0 && colon < id.length() - 1 && id.indexOf(':', colon + 1) < 0;
    }

    /** 这个处理器 ID 是不是本表管的练身器械。 */
    public Optional<Drill> drill(String processorId) {
        return Optional.ofNullable(drills.get(processorId));
    }

    public Set<String> processorIds() {
        return drills.keySet();
    }
}
