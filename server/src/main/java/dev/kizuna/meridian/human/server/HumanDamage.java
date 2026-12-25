package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.protocol.HealthProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageContext;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageSpillover;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import dev.kizuna.meridian.server.BodyDamageHandler;
import dev.kizuna.meridian.server.DefaultBodyDamageHandler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 人体伤害：按致伤机制分配局部损伤，并根据部位总量、要害部位（头、颈、胸）和心的状态裁定死亡。 */
public final class HumanDamage implements BodyDamageHandler {
    private static final double DEATH_HP_RATIO = 0.2;
    /** 要害部位：任何一个 HP 归零就死，不看全身还剩多少。 */
    private static final Set<String> VITAL_PARTS = Set.of("head", "neck", "chest");
    /** 要害器官的种类：身上这一种的器官全都归零就死（人只有一颗心）。按种类认，换过的心也算。 */
    private static final Set<String> VITAL_ORGAN_KINDS = Set.of("human:heart");
    private static final HumanDamageRules.TemplateDefaults templateDefaults = new HumanDamageRules.TemplateDefaults();
    private static volatile HumanDamageRules configuredRules = HumanDamageRules.defaults();
    private final HumanDamageRules rules;
    private final String entityType;

    public HumanDamage() {
        this("minecraft:player");
        // 无 Fabric 的人体内容调用使用玩家类型，仍读取相同的模板配置。
    }

    public HumanDamage(String entityType) {
        this(configuredRules, entityType);
        // 宿主只传实体类型，不提供客户端可控的伤害策略开关。
    }

    public HumanDamage(HumanDamageRules rules, String entityType) {
        // 每个宿主固定启动时的规则；测试可注入独立配置而不影响其他身体。
        this.rules = rules;
        this.entityType = entityType;
    }

    public static void registerTemplateDefaults(String template, String bundledSource) {
        // 附属在模组初始化时指定随包来源，安装服务端配置时再应用服主覆盖。
        templateDefaults.register(template, bundledSource);
    }

    public static void configure(Path file) {
        // 在身体宿主开始工作之前读取一次服务端配置。
        configuredRules = templateDefaults.install(file);
    }

    public static HumanDamageRules configuredRules() {
        // 给不经身体结算的宿主逻辑读同一份配置（没绑身体的目标挨「麻」的退路）。
        return configuredRules;
    }

    @Override
    public byte[] resolve(byte[] payload) {
        // 字节入口：解码校验后走同一套对象计算，编码前再校验输出。
        return HealthProtobuf.encodeResolution(resolve(HealthProtobuf.decodeContext(payload)));
    }

    @Override
    public DamageResolution resolve(DamageContext context) {
        // 读取固定快照与可信伤害；未指定命中时复用框架选点，输出仍由框架逐目标校验。
        var damage = context.getDamage();
        BodySnapshot body = context.getBody();
        HealthTarget hit = DefaultBodyDamageHandler.selectHit(context);
        double protectedDamageShare = damage.getProtectedDamageShare();
        double protectedDamageMultiplier = 1 - protectedDamageShare;
        // 部位硬度在原版护甲（宿主已先算）和本击受保护份额之后结算；硬度为 0 时乘数恰为 1，伤害不变。
        Hardened hardened = hardened(body, hit, damage.getKind());

        // 部位记录总体损伤，内部账户记录不同机制的局部反应；总体 HP 不重复累加这些账户。
        var losses = new ArrayList<HpLoss>();
        double partDamageHp = damage.getDamageHp() * protectedDamageMultiplier * hardened.multiplier();
        DamageSpillover spillover = partLosses(body, hit, partDamageHp, losses);
        if (hit.hasPartId() && damage.getKind() != DamageKind.CUSTOM) {
            distributeLocalDamage(body, hit.getPartId(), damage, protectedDamageMultiplier, hardened, losses);
        }

        // 减不动血量的零头不提交：框架会按精度丢失拒绝整笔伤害。
        losses.removeIf(loss -> !HumanDamageSpillover.moves(currentHp(body, loss.getTarget()), loss.getHp()));

        boolean lethal = lethal(body, losses);
        var result = DamageResolution.newBuilder()
                .setLethal(lethal)
                .addAllLosses(losses);
        if (spillover != null) {
            result.setSpillover(spillover);
        }
        return result.build();
    }

    private static double currentHp(BodySnapshot body, HealthTarget target) {
        // 身上没有的目标当作 0：损失原样留着，交给框架按找不到模块拒绝。
        return switch (target.getModuleCase()) {
            case PART_ID -> body.getPartStatesList().stream().filter(part -> part.getId().equals(target.getPartId()))
                    .mapToDouble(part -> part.getHp()).findFirst().orElse(0);
            case TISSUE_ID -> body.getTissueStatesList().stream()
                    .filter(tissue -> tissue.getId().equals(target.getTissueId()))
                    .mapToDouble(tissue -> tissue.getHp()).findFirst().orElse(0);
            case ORGAN_ID -> body.getOrganStatesList().stream()
                    .filter(organ -> organ.getId().equals(target.getOrganId()))
                    .mapToDouble(organ -> organ.getHp()).findFirst().orElse(0);
            case MODULE_NOT_SET -> 0;
        };
    }

    /** 这一下部位硬度的减伤乘数，和它护哪几层（部位本身总是护）。 */
    private record Hardened(double multiplier, Set<String> layers) {
        double layer(String name) {
            return layers.contains(name) ? multiplier : 1;
        }
    }

    private static Hardened hardened(BodySnapshot body, HealthTarget hit, DamageKind kind) {
        // 精确命中组织或器官的不算部位硬度；点数来自永久成长账。
        var rules = HumanGrowthRules.configured().hardness();
        if (!hit.hasPartId()) {
            return new Hardened(1, Set.of());
        }
        double fraction = rules.fraction(HumanGrowth.hardness(body, hit.getPartId()), kind);
        return new Hardened(1 - fraction, rules.layers());
    }

    private DamageSpillover partLosses(BodySnapshot body, HealthTarget hit, double hp, List<HpLoss> losses) {
        // 精确组织/器官命中不跨部位；开关关闭时沿用 Framework 的单目标过量裁剪。
        String templateId = body.getTemplate().getId();
        if (!hit.hasPartId() || !rules.enabled(entityType, templateId)) {
            losses.add(HpLoss.newBuilder().setTarget(hit).setHp(hp).build());
            return null;
        }
        double available = body.getPartStatesList().stream()
                .filter(part -> part.getId().equals(hit.getPartId()))
                .findFirst().orElseThrow().getHp();
        double direct = Math.min(hp, available);
        if (direct > 0) {
            losses.add(HumanDamageSpillover.loss(hit.getPartId(), direct));
        }
        double overflow = hp - direct;
        if (overflow == 0) {
            return null;
        }
        double multiplier = rules.multiplier(templateId, hit.getPartId());
        DamageSpillover spillover = HumanDamageSpillover.distribute(body, hit, overflow, multiplier);
        losses.addAll(spillover.getLossesList());
        return spillover;
    }

    private static boolean lethal(BodySnapshot body, List<HpLoss> losses) {
        // 将所有明确部位剂量一起投影后使用原有死亡规则，组织和器官不重复计入总 HP。
        Map<String, Double> partLosses = new HashMap<>();
        for (HpLoss loss : losses) {
            if (loss.getTarget().hasPartId()) {
                partLosses.put(loss.getTarget().getPartId(), loss.getHp());
            }
        }
        var projectedPartHp = new ArrayList<Double>();
        boolean vitalDestroyed = false;
        for (var part : body.getPartStatesList()) {
            double loss = partLosses.getOrDefault(part.getId(), 0.0);
            double remainingHp = Math.max(0, part.getHp() - loss);
            projectedPartHp.add(remainingHp);
            if (VITAL_PARTS.contains(part.getId()) && remainingHp == 0) {
                vitalDestroyed = true;
            }
        }

        // 使用补偿求和，避免多个小数累加把恰好 20% 的边界误判为死亡。
        double totalPartHp = projectedPartHp.stream().mapToDouble(Double::doubleValue).sum();
        double maximumPartHp = body.getStructure().getPartsList().stream()
                .mapToDouble(part -> part.getMaxHp()).sum();

        // 总部位 HP 严格低于 20%，或头、颈、胸任一个归零，或心归零才死亡；别的器官归零只是该器官失能。
        return vitalDestroyed || vitalOrganDestroyed(body, losses) || totalPartHp < maximumPartHp * DEATH_HP_RATIO;
    }

    private static boolean vitalOrganDestroyed(BodySnapshot body, List<HpLoss> losses) {
        // 把这一下落在各器官上的剂量加起来投影；身上有要害种类的器官、而且这一种全都归零才算。摘掉了的不算。
        Map<String, Double> organLosses = new HashMap<>();
        for (HpLoss loss : losses) {
            if (loss.getTarget().hasOrganId()) {
                organLosses.merge(loss.getTarget().getOrganId(), loss.getHp(), Double::sum);
            }
        }
        Map<String, Double> remaining = new HashMap<>();
        for (var organ : body.getOrganStatesList()) {
            remaining.put(organ.getId(), Math.max(0, organ.getHp() - organLosses.getOrDefault(organ.getId(), 0.0)));
        }
        for (String kind : VITAL_ORGAN_KINDS) {
            List<String> ids = body.getStructure().getOrgansList().stream()
                    .filter(organ -> organ.getKind().equals(kind)).map(organ -> organ.getId()).toList();
            if (!ids.isEmpty() && ids.stream().allMatch(id -> remaining.get(id) == 0)) {
                return true;
            }
        }
        return false;
    }

    private static void distributeLocalDamage(BodySnapshot body, String partId, DamageBody damage,
                                              double protectedDamageMultiplier, Hardened hardened,
                                              List<HpLoss> losses) {
        // 先从实际构型取得同一部位的组织；替换或移除器官后不再按旧模板 ID 分配。
        double damageHp = damage.getDamageHp();
        DamageProfile profile = profile(damage.getKind());
        List<HealthTarget> skin = tissueTargets(body, partId, "human:skin");
        List<HealthTarget> muscle = tissueTargets(body, partId, "human:muscle");
        List<HealthTarget> bone = tissueTargets(body, partId, "human:bone");
        List<HealthTarget> organs = body.getStructure().getOrgansList().stream()
                .filter(organ -> organ.getPartId().equals(partId))
                .map(organ -> HealthTarget.newBuilder().setOrganId(organ.getId()).build())
                .toList();
        if (damage.hasOrganShare() && !organs.isEmpty()) {
            // 透劲只在这个部位真有器官时起作用；没有器官的部位照原来的比例分给当地组织。
            profile = profile.through(damage.getOrganShare());
        }
        List<DamageGroup> groups = List.of(
                new DamageGroup(skin, profile.skin(), protectedDamageMultiplier * hardened.layer("skin")),
                new DamageGroup(muscle, profile.muscle(), hardened.layer("muscle")),
                new DamageGroup(bone, profile.bone(), protectedDamageMultiplier * hardened.layer("bone")),
                new DamageGroup(organs, profile.organ(), hardened.layer("organ")));

        // 缺少某层时只在实际存在且有配置权重的层之间重新分配；不转移到身体别处。
        double availableWeight = groups.stream()
                .filter(group -> !group.targets().isEmpty())
                .mapToDouble(DamageGroup::weight)
                .sum();
        if (availableWeight == 0) {
            return;
        }

        // 同类内部均分；已经受损的模块仍承担该层分额，饱和损失由框架裁剪到零。
        for (DamageGroup group : groups) {
            if (group.targets().isEmpty() || group.weight() == 0) {
                continue;
            }
            double groupShare = group.weight() / availableWeight;
            double originalHpPerTarget = damageHp * groupShare / group.targets().size();
            double hpPerTarget = originalHpPerTarget * group.protectedDamageMultiplier();
            if (hpPerTarget == 0) {
                // 极小浮点剂量可能下溢；保留部位主损失，不生成协议不允许的零剂量。
                continue;
            }
            for (HealthTarget target : group.targets()) {
                losses.add(HpLoss.newBuilder().setTarget(target).setHp(hpPerTarget).build());
            }
        }
    }

    private static List<HealthTarget> tissueTargets(BodySnapshot body, String partId, String tissueKind) {
        // 只按所属部位与组织类型查询，具体肌肉、骨组名称不参与伤害算法。
        return body.getStructure().getTissuesList().stream()
                .filter(tissue -> tissue.getPartId().equals(partId) && tissue.getKind().equals(tissueKind))
                .map(tissue -> HealthTarget.newBuilder().setTissueId(tissue.getId()).build())
                .toList();
    }

    private static DamageProfile profile(DamageKind kind) {
        // 顺序为皮肤、肌肉、骨骼、器官；这是人体首轮游戏数值，不是通用框架规则。
        return switch (kind) {
            case BLUNT -> new DamageProfile(.10, .35, .45, .10);
            case CUTTING -> new DamageProfile(.60, .35, 0, .05);
            case PIERCING -> new DamageProfile(.10, .20, .10, .60);
            case HEAT -> new DamageProfile(.70, .25, 0, .05);
            case COLD -> new DamageProfile(.40, .45, .05, .10);
            case ELECTRIC -> new DamageProfile(.10, .35, 0, .55);
            case CORROSIVE -> new DamageProfile(.80, .20, 0, 0);
            case TOXIC -> new DamageProfile(0, .20, 0, .80);
            default -> throw HumanErrors.invalid(HumanErrors.INVALID_DAMAGE_KIND);
        };
    }

    private record DamageProfile(double skin, double muscle, double bone, double organ) {
        DamageProfile through(double organShare) {
            // 透劲：器官那一份抬到给定份额，剩下的按原比例分给皮、肌肉、骨；原来这三层都没有份时全归器官。
            double rest = skin + muscle + bone;
            if (rest == 0) {
                return new DamageProfile(0, 0, 0, 1);
            }
            double scale = (1 - organShare) / rest;
            return new DamageProfile(skin * scale, muscle * scale, bone * scale, organShare);
        }
    }

    private record DamageGroup(List<HealthTarget> targets, double weight, double protectedDamageMultiplier) { }
}
