package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.config.TomlFile;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthSource;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import org.tomlj.TomlArray;
import org.tomlj.TomlTable;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 永久成长的上限、换算、半衰期、硬度和死亡保留规则；服务端启动时固定，数值全是占位待用户定。 */
public final class HumanGrowthRules {
    public static final String FILE_NAME = "meridian-human-growth.toml";
    private static final Set<String> HARDNESS_LAYERS = Set.of("skin", "muscle", "bone", "organ");
    private static volatile HumanGrowthRules configured = defaults();

    /** 成长对象的类别：肌肉三项、器官七项、部位血量、部位硬度。 */
    public enum Kind {
        MUSCLE_STRENGTH, MUSCLE_BURST, MUSCLE_ENDURANCE,
        ORGAN_INTAKE, ORGAN_RECOVERY, ORGAN_THROUGHPUT, ORGAN_DETOX, ORGAN_DIGESTION, ORGAN_CAPACITY, ORGAN_ENDURANCE,
        PART_HP, PART_HARDNESS;

        String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind of(GrowthTarget target) {
            // 对象的具体 ID 不影响规则，只看它是哪一类。
            return switch (target.getTargetCase()) {
                case MUSCLE -> switch (target.getMuscle().getStat()) {
                    case MUSCLE_STRENGTH -> MUSCLE_STRENGTH;
                    case MUSCLE_BURST -> MUSCLE_BURST;
                    case MUSCLE_ENDURANCE -> MUSCLE_ENDURANCE;
                    case MUSCLE_STAT_UNSPECIFIED, UNRECOGNIZED -> throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
                };
                case ORGAN -> organ(target.getOrgan().getStat());
                case PART_HP -> PART_HP;
                case PART_HARDNESS -> PART_HARDNESS;
                case TARGET_NOT_SET -> throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
            };
        }

        private static Kind organ(OrganStat stat) {
            return switch (stat) {
                case ORGAN_INTAKE -> ORGAN_INTAKE;
                case ORGAN_RECOVERY -> ORGAN_RECOVERY;
                case ORGAN_THROUGHPUT -> ORGAN_THROUGHPUT;
                case ORGAN_DETOX -> ORGAN_DETOX;
                case ORGAN_DIGESTION -> ORGAN_DIGESTION;
                case ORGAN_CAPACITY -> ORGAN_CAPACITY;
                case ORGAN_ENDURANCE -> ORGAN_ENDURANCE;
                case ORGAN_STAT_UNSPECIFIED, UNRECOGNIZED -> throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
            };
        }
    }

    /** 上限怎么分：各来源各自一份再受总上限约束，或所有来源共用总上限。 */
    public enum CapMode { PER_SOURCE, SHARED }

    /** 一类对象的规则：所有来源合计上限、每 1.0 成长要巩固的负荷、巩固与衰减半衰期（秒，0 = 不衰减）。 */
    public record Target(double cap, double loadPerGrowth, double consolidationHalfLifeSeconds,
                         double decayHalfLifeSeconds) { }

    /** 硬度：每点减伤比例、封顶、各伤害机制系数、除部位外还护哪几层。 */
    public record Hardness(double fractionPerPoint, double maxFraction, Map<DamageKind, Double> kinds,
                           Set<String> layers) {
        /** 这一下按部位硬度点数减掉的比例。 */
        public double fraction(double points, DamageKind kind) {
            if (points <= 0) {
                return 0;
            }
            return Math.min(maxFraction, points * fractionPerPoint * kinds.getOrDefault(kind, 0.0));
        }
    }

    /** 训练法里一个肌肉用途标签的权重：每焦耳训练功另记多少负荷到各项。 */
    public record TrainingWeights(double strength, double burst, double endurance, double partHp,
                                  double partHardness) { }

    /**
     * 练法里的一项：完成一次功法给哪一类成长记多少待巩固负荷。
     * 肌肉三项按组织标签（tissueTag）或组织 ID（ids）选肌肉，部位两项按部位 ID，器官各项按器官 ID；
     * 每个被选中的对象各记一份 load。
     */
    public record MethodGrant(Kind kind, String tissueTag, java.util.List<String> ids, double load) {
        public MethodGrant {
            ids = java.util.List.copyOf(ids);
        }
    }

    /** 伤处怎么算：低于门槛一刀切记 0，或按血量比例渐变打折。 */
    public enum InjuryMode { CUTOFF, SCALED }

    /**
     * 练法的身体规则：越累长得越少、伤处不长（或少长）。
     * 疲劳按起式那一刻算；全累时系数 = 1 − fatigueWeight。伤处按收势那一刻的血量比例算。
     */
    public record MethodBody(double fatigueWeight, InjuryMode injuryMode, double injuredBelow) {
        /** 默认值，旧配置文件没有这一节时用；待用户定。 */
        public static final MethodBody DEFAULTS = new MethodBody(0.8, InjuryMode.CUTOFF, 0.75);

        /** 疲劳比例（0 = 不累，1 = 全累）对应的成长系数。 */
        public double freshness(double fatigueFraction) {
            return 1 - fatigueWeight * Math.clamp(fatigueFraction, 0, 1);
        }

        /** 血量比例（1 = 满）对应的成长系数：一刀切时低于门槛记 0；渐变时满血 1、门槛处及以下 0，中间按比例。 */
        public double health(double hpFraction) {
            double fraction = Math.clamp(hpFraction, 0, 1);
            if (injuryMode == InjuryMode.CUTOFF) {
                return fraction < injuredBelow ? 0 : 1;
            }
            if (injuredBelow >= 1) {
                return fraction >= 1 ? 1 : 0;
            }
            return Math.clamp((fraction - injuredBelow) / (1 - injuredBelow), 0, 1);
        }
    }

    /**
     * 按时长记份的练法（吐纳、闭气潜水、尝毒）：每做满 seconds 秒记一份练法表里的负荷；
     * 同一游戏日第 n 份（从 0 数）乘 decay^n，当天记满 dailyCap 份后不再记（0 = 不封顶）。
     */
    public record Timed(double seconds, double decay, int dailyCap) {
        /** 当天已经记过 count 份时，下一份的系数；封顶后为 0。 */
        public double share(int count) {
            if (dailyCap > 0 && count >= dailyCap) {
                return 0;
            }
            return Math.pow(decay, count);
        }
    }

    /**
     * 饮食的每日封顶：杂食当天最多记 dailyKinds 样不同的食物，同一样长身体的食物当天最多记 dailyServings 份。
     * 0 = 这一路关掉。
     */
    public record Meals(int dailyKinds, int dailyServings) {
        /** 整节不写时饮食什么也不长。 */
        static final Meals OFF = new Meals(0, 0);
    }

    private static final Set<String> TRAINING_KEYS = Set.of("strength", "burst", "endurance", "part_hp",
            "part_hardness");
    private final Map<Kind, Target> targets;
    private final CapMode capMode;
    private final Map<GrowthSource, Double> sourceShares;
    private final Hardness hardness;
    private final double deathKeepFraction;
    private final Map<String, TrainingWeights> training;
    private final Map<String, java.util.List<MethodGrant>> methods;
    private final MethodBody methodBody;
    private final Map<String, Timed> timed;
    private final Meals meals;

    private HumanGrowthRules(Map<Kind, Target> targets, CapMode capMode, Map<GrowthSource, Double> sourceShares,
                             Hardness hardness, double deathKeepFraction, Map<String, TrainingWeights> training,
                             Map<String, java.util.List<MethodGrant>> methods, MethodBody methodBody,
                             Map<String, Timed> timed, Meals meals) {
        // 规则只读，一次事务中途不会读到改过的值。
        this.targets = Map.copyOf(targets);
        this.capMode = capMode;
        this.sourceShares = Map.copyOf(sourceShares);
        this.hardness = hardness;
        this.deathKeepFraction = deathKeepFraction;
        this.training = Map.copyOf(training);
        this.methods = Map.copyOf(methods);
        this.methodBody = methodBody;
        this.timed = Map.copyOf(timed);
        this.meals = meals;
    }

    /** 饮食（杂食、长身体的食物）的每日封顶。 */
    public Meals meals() {
        // 吃完一样东西时由 HumanMeals 读。
        return meals;
    }

    /** 练法的身体规则（疲劳、伤处）。 */
    public MethodBody methodBody() {
        return methodBody;
    }

    /** 按时长记份的练法节奏；不是这类练法时返回空。 */
    public java.util.Optional<Timed> timed(String methodId) {
        return java.util.Optional.ofNullable(timed.get(methodId));
    }

    /** 按功法 ID 查练法；这门功法不是练法时返回空表。 */
    public java.util.List<MethodGrant> method(String techniqueId) {
        return methods.getOrDefault(techniqueId, java.util.List.of());
    }

    /** 已配置的练法所对应的功法 ID。 */
    public Set<String> methodTechniques() {
        return methods.keySet();
    }

    /** 按肌肉用途标签查训练权重；没配的标签返回空。 */
    public java.util.Optional<TrainingWeights> training(String tag) {
        return java.util.Optional.ofNullable(training.get(tag));
    }

    public static HumanGrowthRules defaults() {
        // 无 Minecraft 宿主的测试也从随包数据读初值。
        return parse(TomlFile.resource(HumanGrowthRules.class, "/" + FILE_NAME));
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置；损坏配置明确拒绝启动。
        configured = TomlFile.load(file, HumanGrowthRules.class, "/" + FILE_NAME, HumanGrowthRules::parse);
    }

    public static HumanGrowthRules configured() {
        return configured;
    }

    public Target target(Kind kind) {
        return targets.get(kind);
    }

    public CapMode capMode() {
        return capMode;
    }

    /** 这一类对象里某个来源自己最多能占多少；共用模式下就是总上限。 */
    public double sourceCap(Kind kind, GrowthSource source) {
        double cap = target(kind).cap();
        if (capMode == CapMode.SHARED) {
            return cap;
        }
        Double share = sourceShares.get(source);
        if (share == null) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
        }
        return cap * share;
    }

    public Hardness hardness() {
        return hardness;
    }

    public double deathKeepFraction() {
        return deathKeepFraction;
    }

    public static HumanGrowthRules parse(String text) {
        // 每一类都必须写全；缺一项就拒绝，不悄悄补零。
        var parsed = TomlFile.parse(text, FILE_NAME);
        if (!(parsed.get("targets") instanceof TomlTable targetTable)
                || !(parsed.get("hardness") instanceof TomlTable hardnessTable)
                || !(parsed.get("death") instanceof TomlTable death)
                || !(parsed.get("caps") instanceof TomlTable caps)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        var targets = new EnumMap<Kind, Target>(Kind.class);
        for (Kind kind : Kind.values()) {
            if (!(targetTable.get(kind.key()) instanceof TomlTable table)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            targets.put(kind, new Target(nonNegative(table, "cap"), positive(table, "load_per_growth"),
                    positive(table, "consolidation_half_life_seconds"), nonNegative(table, "decay_half_life_seconds")));
        }
        return new HumanGrowthRules(targets, capMode(caps), sourceShares(caps), hardness(hardnessTable),
                fraction(death, "keep_fraction"), training(parsed.getTable("training")),
                methods(parsed.getTable("methods")), methodBody(parsed.getTable("method_body")),
                timed(parsed.getTable("timed")), meals(parsed.getTable("meals")));
    }

    private static Meals meals(TomlTable table) {
        // 这一节可以整节不写；写了就两项都要写，只收不小于 0 的整数。
        if (table == null) {
            return Meals.OFF;
        }
        if (!table.keySet().equals(Set.of("daily_kinds", "daily_servings"))) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return new Meals(count(table, "daily_kinds"), count(table, "daily_servings"));
    }

    private static int count(TomlTable table, String key) {
        // 份数必须是不小于 0 的 int32 整数。
        if (!(table.get(key) instanceof Long value) || value < 0 || value > Integer.MAX_VALUE) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return value.intValue();
    }

    private static MethodBody methodBody(TomlTable table) {
        // 这一节可以不写，用默认值；写了就三项都要写对。
        if (table == null) {
            return MethodBody.DEFAULTS;
        }
        for (String key : table.keySet()) {
            if (!Set.of("fatigue_weight", "injury_mode", "injured_below").contains(key)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
        }
        if (!(table.get("injury_mode") instanceof String name)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        InjuryMode mode = switch (name) {
            case "cutoff" -> InjuryMode.CUTOFF;
            case "scaled" -> InjuryMode.SCALED;
            default -> throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        };
        return new MethodBody(fraction(table, "fatigue_weight"), mode, fraction(table, "injured_below"));
    }

    private static Map<String, Timed> timed(TomlTable table) {
        // 这一节可以整节不写（没有按时长记份的练法）；每门写 seconds，decay 缺省 1（不递减），daily_cap 缺省 0（不封顶）。
        if (table == null) {
            return Map.of();
        }
        var result = new java.util.HashMap<String, Timed>();
        for (String id : table.keySet()) {
            if (!(table.get(java.util.List.of(id)) instanceof TomlTable rhythm) || !id.contains(":")) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            for (String key : rhythm.keySet()) {
                if (!Set.of("seconds", "decay", "daily_cap").contains(key)) {
                    throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
                }
            }
            double cap = optional(rhythm, "daily_cap");
            if (cap != Math.rint(cap) || cap > Integer.MAX_VALUE) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            double decay = rhythm.get("decay") == null ? 1 : fraction(rhythm, "decay");
            result.put(id, new Timed(positive(rhythm, "seconds"), decay, (int) cap));
        }
        return result;
    }

    private static CapMode capMode(TomlTable caps) {
        // 只认两档，写错就拒绝启动。
        Object mode = caps.get("mode");
        if ("per_source".equals(mode)) {
            return CapMode.PER_SOURCE;
        }
        if ("shared".equals(mode)) {
            return CapMode.SHARED;
        }
        throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
    }

    private static Map<GrowthSource, Double> sourceShares(TomlTable caps) {
        // 每个来源都要写份额（占总上限的比例）；共用模式下也校验，切档时不用再补。
        if (!(caps.get("source_share") instanceof TomlTable table)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        var shares = new EnumMap<GrowthSource, Double>(GrowthSource.class);
        for (GrowthSource source : GrowthSource.values()) {
            if (source == GrowthSource.GROWTH_SOURCE_UNSPECIFIED || source == GrowthSource.UNRECOGNIZED) {
                continue;
            }
            String key = source.name().substring("GROWTH_SOURCE_".length()).toLowerCase(Locale.ROOT);
            shares.put(source, fraction(table, key));
        }
        if (table.keySet().size() != shares.size()) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return shares;
    }

    private static Map<String, TrainingWeights> training(TomlTable table) {
        // 这一节可以整节不写；写了的标签每项默认 0，只认已知键。
        var result = new java.util.HashMap<String, TrainingWeights>();
        if (table == null) {
            return result;
        }
        for (String tag : table.keySet()) {
            if (!(table.get(java.util.List.of(tag)) instanceof TomlTable weights) || !tag.contains(":")) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            for (String key : weights.keySet()) {
                if (!TRAINING_KEYS.contains(key)) {
                    throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
                }
            }
            result.put(tag, new TrainingWeights(optional(weights, "strength"), optional(weights, "burst"),
                    optional(weights, "endurance"), optional(weights, "part_hp"), optional(weights, "part_hardness")));
        }
        return result;
    }

    private static Map<String, java.util.List<MethodGrant>> methods(TomlTable table) {
        // 这一节可以整节不写；每门功法下按成长类别各写一项，选择器必须和类别对得上。
        var result = new java.util.HashMap<String, java.util.List<MethodGrant>>();
        if (table == null) {
            return result;
        }
        for (String techniqueId : table.keySet()) {
            if (!(table.get(java.util.List.of(techniqueId)) instanceof TomlTable grants) || !techniqueId.contains(":")) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            var list = new java.util.ArrayList<MethodGrant>();
            for (String key : grants.keySet()) {
                Kind kind = java.util.Arrays.stream(Kind.values()).filter(item -> item.key().equals(key)).findFirst()
                        .orElseThrow(() -> HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES));
                if (!(grants.get(java.util.List.of(key)) instanceof TomlTable grant)) {
                    throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
                }
                list.add(methodGrant(kind, grant));
            }
            result.put(techniqueId, java.util.List.copyOf(list));
        }
        return result;
    }

    private static MethodGrant methodGrant(Kind kind, TomlTable grant) {
        // 肌肉写 tissue_tag 和/或 tissues（直接列组织 ID，给胸大肌这类没有用途标签的肌肉）；部位写 parts；器官写 organs。
        // 多写、少写或写错类型都拒绝。
        boolean muscle = kind == Kind.MUSCLE_STRENGTH || kind == Kind.MUSCLE_BURST || kind == Kind.MUSCLE_ENDURANCE;
        boolean part = kind == Kind.PART_HP || kind == Kind.PART_HARDNESS;
        Set<String> allowed = muscle ? Set.of("load", "tissue_tag", "tissues")
                : Set.of("load", part ? "parts" : "organs");
        for (String key : grant.keySet()) {
            if (!allowed.contains(key)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
        }
        double load = positive(grant, "load");
        if (!muscle) {
            return new MethodGrant(kind, "", ids(grant, part ? "parts" : "organs"), load);
        }
        String tag = "";
        if (grant.get("tissue_tag") != null) {
            if (!(grant.get("tissue_tag") instanceof String value) || !value.contains(":")) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            tag = value;
        }
        var tissues = grant.get("tissues") == null ? java.util.List.<String>of() : ids(grant, "tissues");
        if (tag.isEmpty() && tissues.isEmpty()) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return new MethodGrant(kind, tag, tissues, load);
    }

    private static java.util.List<String> ids(TomlTable grant, String key) {
        // 非空、不重复的 ID 列表。
        if (!(grant.get(key) instanceof TomlArray array) || array.isEmpty()) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        var ids = new java.util.ArrayList<String>();
        for (int index = 0; index < array.size(); index++) {
            if (!(array.get(index) instanceof String id) || id.isBlank() || ids.contains(id)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            ids.add(id);
        }
        return ids;
    }

    private static double optional(TomlTable table, String key) {
        return table.get(key) == null ? 0 : nonNegative(table, key);
    }

    private static Hardness hardness(TomlTable table) {
        // 系数表只认已知伤害机制，没列出的机制系数为 0。
        if (!(table.get("kinds") instanceof TomlTable kindTable) || !(table.get("layers") instanceof TomlArray array)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        var kinds = new EnumMap<DamageKind, Double>(DamageKind.class);
        for (String key : kindTable.keySet()) {
            DamageKind kind;
            try {
                kind = DamageKind.valueOf(key.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            kinds.put(kind, fraction(kindTable, key));
        }
        var layers = new HashSet<String>();
        for (int index = 0; index < array.size(); index++) {
            if (!(array.get(index) instanceof String layer) || !HARDNESS_LAYERS.contains(layer)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
            }
            layers.add(layer);
        }
        return new Hardness(nonNegative(table, "fraction_per_point"), fraction(table, "max_fraction"),
                Map.copyOf(kinds), Set.copyOf(layers));
    }

    private static double number(TomlTable table, String key) {
        // 整数和小数都收，其他类型拒绝。
        Object value = table.get(key);
        if (value instanceof Double number && Double.isFinite(number)) {
            return number;
        }
        if (value instanceof Long number) {
            return number;
        }
        throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
    }

    private static double nonNegative(TomlTable table, String key) {
        double value = number(table, key);
        if (value < 0) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return value;
    }

    private static double positive(TomlTable table, String key) {
        double value = number(table, key);
        if (value <= 0) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return value;
    }

    private static double fraction(TomlTable table, String key) {
        double value = number(table, key);
        if (value < 0 || value > 1) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH_RULES);
        }
        return value;
    }
}
