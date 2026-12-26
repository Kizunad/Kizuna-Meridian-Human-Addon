package dev.kizuna.meridian.human;

import dev.kizuna.meridian.core.BodyId;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.human.server.HumanBirth;
import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanDamage;
import dev.kizuna.meridian.protocol.AddonProtobuf;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.*;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.*;
import dev.kizuna.meridian.server.*;
import org.junit.Test;

import java.util.List;
import java.util.EnumMap;
import java.util.Optional;

import static org.junit.Assert.*;

/** 整体回归：人体内容通过公开健康接口执行，框架只提交附属裁定。 */
public class HumanHealthTest {
    private static final double LAYERED_HP = 9;
    private static final List<String> LAYER_KINDS = List.of("human:skin", "human:muscle", "human:bone");

    private static final double NECK_MAX_HP = 10;
    private static final double CHEST_MAX_HP = 40;
    private static final double ABDOMEN_MAX_HP = 30;
    private static final double ALMOST = 0.5;
    private static final double HEART_MAX_HP = 20;
    private static final double OVERKILL = 1000;
    private static final double BLOW_HP = 6;

    @Test
    public void skinBoneMuscleOrganAndPartHaveIndependentHealth() {
        // 使用实际导出的模板出生，保证骨组声明、状态和内容协议一致。
        BodySnapshot initial = body();
        assertEquals(60, initial.structure().tissues().size());
        assertEquals(23, initial.structure().tissues().stream()
                .filter(tissue -> tissue.kind().value().equals("human:bone")).count());
        assertEquals(initial.structure().tissues().size(), initial.tissueStates().size());
        for (var tissue : initial.structure().tissues()) {
            double hp = initial.tissueStates().stream().filter(state -> state.id().equals(tissue.id()))
                    .findFirst().orElseThrow().hp();
            assertEquals(tissue.maxHp(), hp, 0);
        }

        var store = new InMemoryBodyStore(List.of(initial), List.of());
        var handler = handler(store);
        List<HealthTarget> targets = List.of(
                HealthTarget.newBuilder().setTissueId("left_upper_arm_skin").build(),
                HealthTarget.newBuilder().setTissueId("bone_left_humerus").build(),
                HealthTarget.newBuilder().setTissueId("left_biceps_brachii").build(),
                HealthTarget.newBuilder().setOrganId("left_lung").build(),
                HealthTarget.newBuilder().setPartId("left_upper_arm").build());
        for (int index = 0; index < targets.size(); index++) {
            // 每次伤后完整治疗，再比较完整快照；相邻账户、真元和疲劳不得连带变化。
            HealthTarget target = targets.get(index);
            commit(handler, store, "damage-" + index, damage(target, 1));
            BodySnapshot hurt = current(store);
            assertFalse(hurt.vitality().dead());
            assertEquals(initial.totalQi(), hurt.totalQi(), 0);
            commit(handler, store, "heal-" + index, BodyCommand.newBuilder().setHealBody(
                    HealBody.newBuilder().setSourceId("test:medicine")
                            .addDoses(Healing.newBuilder().setTarget(target).setHp(1))));
            assertEquals(BodyProtobuf.toMessage(initial).toBuilder().setRevision(current(store).revision()).build(),
                    BodyProtobuf.toMessage(current(store)));
        }

        // 普通器官失能不等于死亡，也不能暗中损伤胸部或另一侧肺。
        commit(handler, store, "organ-disabled", damage(HealthTarget.newBuilder().setOrganId("left_lung").build(), 1000));
        BodySnapshot disabled = current(store);
        assertEquals(0, disabled.organStates().stream().filter(organ -> organ.id().value().equals("left_lung"))
                .findFirst().orElseThrow().hp(), 0);
        assertFalse(disabled.vitality().dead());
        assertEquals(initial.partStates(), disabled.partStates());
    }

    @Test
    public void humanDeathUsesHeadAndStrictTwentyPercentBoundary() {
        // 恰好 20% 必须存活；一次真实伤害低于该边界才交由框架清账。
        var boundary = BodyProtobuf.toMessage(body()).toBuilder();
        for (int index = 0; index < boundary.getPartStatesCount(); index++) {
            var part = boundary.getPartStates(index);
            double maximum = boundary.getStructure().getPartsList().stream()
                    .filter(definition -> definition.getId().equals(part.getId())).findFirst().orElseThrow().getMaxHp();
            boundary.setPartStates(index, part.toBuilder().setHp(maximum * 0.2));
        }
        BodySnapshot initial = BodyProtobuf.fromMessage(boundary.build());
        var store = new InMemoryBodyStore(List.of(initial), List.of());
        var handler = handler(store);
        commit(handler, store, "boundary", damage(HealthTarget.newBuilder().setTissueId("chest_skin").build(), 1));
        assertFalse(current(store).vitality().dead());
        commit(handler, store, "below-boundary", damage(HealthTarget.newBuilder().setPartId("chest").build(), 1));
        assertTrue(current(store).vitality().dead());
        assertEquals(0, current(store).totalQi(), 0);
        assertEquals(initial.totalQi(), store.environmentQi().totalQi(), 1e-9);

        // 头部归零独立致死，不要求全身其余部位也先跌到阈值。
        var headStore = new InMemoryBodyStore(List.of(body()), List.of());
        commit(handler(headStore), headStore, "head-destroyed",
                damage(HealthTarget.newBuilder().setPartId("head").build(), 20));
        assertTrue(current(headStore).vitality().dead());
    }

    @Test
    public void roundingResidueBeyondThePartDoesNotRejectTheHit() {
        // 剂量只比部位余血多一个浮点零头（0.1 + 0.2 对 0.3）：零头摊到别处减不动血量，整笔伤害仍要照常提交。
        HealthTarget arm = HealthTarget.newBuilder().setPartId("left_upper_arm").build();
        var worn = BodyProtobuf.toMessage(body()).toBuilder();
        for (int index = 0; index < worn.getPartStatesCount(); index++) {
            if (worn.getPartStates(index).getId().equals(arm.getPartId())) {
                worn.setPartStates(index, worn.getPartStates(index).toBuilder().setHp(0.3));
            }
        }
        var store = new InMemoryBodyStore(List.of(BodyProtobuf.fromMessage(worn.build())), List.of());
        var handler = handler(store);
        commit(handler, store, "residue", damage(arm, 0.1 + 0.2));
        for (var part : current(store).partStates()) {
            double before = worn.getPartStatesList().stream().filter(state -> state.getId().equals(part.id().value()))
                    .findFirst().orElseThrow().getHp();
            assertEquals(part.id().value(), part.id().value().equals(arm.getPartId()) ? 0 : before, part.hp(), 0);
        }

        // 整次伤害本身就只剩零头（例如被吸收到只差一点）：同样提交，一处血也不动。
        BodySnapshot before = current(store);
        for (HealthTarget target : List.of(HealthTarget.newBuilder().setPartId("chest").build(),
                HealthTarget.newBuilder().setTissueId("chest_skin").build(),
                HealthTarget.newBuilder().setOrganId("heart").build())) {
            commit(handler, store, "speck-" + target.getModuleCase(), damage(target, 1e-17));
        }
        assertEquals(before.partStates(), current(store).partStates());
        assertEquals(before.tissueStates(), current(store).tissueStates());
        assertEquals(before.organStates(), current(store).organStates());
    }

    @Test
    public void neckOrChestAtZeroKillsWhileOtherPartsAtZeroDoNot() {
        // 颈（上限 10）、胸（上限 40）和头一样是要害：归零就死，这时全身其余部位都是满的，离 20% 的线还远。
        // 差一点没归零不死；腹部、骨盆这些不是要害的部位归零也不死。
        assertTrue(deadAfter("neck", NECK_MAX_HP));
        assertTrue(deadAfter("chest", CHEST_MAX_HP));
        assertFalse(deadAfter("neck", NECK_MAX_HP - ALMOST));
        assertFalse(deadAfter("chest", CHEST_MAX_HP - ALMOST));
        assertFalse(deadAfter("abdomen", ABDOMEN_MAX_HP));
        assertFalse(deadAfter("pelvis", ABDOMEN_MAX_HP));
    }

    @Test
    public void heartAtZeroKillsWhileOtherOrgansAtZeroDoNot() {
        // 心（上限 20）是要害器官：归零就死，这时胸和别的部位都是满的。差一点没归零不死；肺、脑归零不死。
        assertTrue(deadAfterOrgan("heart", HEART_MAX_HP));
        assertFalse(deadAfterOrgan("heart", HEART_MAX_HP - ALMOST));
        assertFalse(deadAfterOrgan("left_lung", OVERKILL));
        assertFalse(deadAfterOrgan("brain", OVERKILL));
    }

    @Test
    public void chestBlowThatFinishesAWoundedHeartKillsWithTheChestStillWhole() {
        // 心先被直接打到只剩 0.5（人还活着），再往胸上来一下穿刺：穿刺有六成落在胸里的脏器上，心这一下归零，
        // 人当场死，这时胸还剩大半。同样的一下打在心完好的人胸上不死。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        var handler = handler(store);
        commit(handler, store, "wound", damage(HealthTarget.newBuilder().setOrganId("heart").build(),
                HEART_MAX_HP - ALMOST));
        assertFalse(current(store).vitality().dead());
        commit(handler, store, "blow", piercedChest());
        BodySnapshot dead = current(store);
        assertTrue(dead.vitality().dead());
        assertEquals(0, organHp(dead, "heart"), 0);
        double chest = dead.partStates().stream().filter(part -> part.id().value().equals("chest"))
                .findFirst().orElseThrow().hp();
        assertEquals(CHEST_MAX_HP - BLOW_HP, chest, 0);
        var wholeStore = new InMemoryBodyStore(List.of(body()), List.of());
        commit(handler(wholeStore), wholeStore, "blow", piercedChest());
        assertFalse(current(wholeStore).vitality().dead());
    }

    private static BodyCommand.Builder piercedChest() {
        // 胸上挨一下穿刺。
        var blow = damage(HealthTarget.newBuilder().setPartId("chest").build(), BLOW_HP);
        return blow.setDamageBody(blow.getDamageBody().toBuilder().setKind(DamageKind.PIERCING));
    }

    private static boolean deadAfterOrgan(String organId, double hp) {
        // 新身体的这个器官直接挨这么多伤害以后死没死。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        commit(handler(store), store, "hit-" + organId,
                damage(HealthTarget.newBuilder().setOrganId(organId).build(), hp));
        return current(store).vitality().dead();
    }

    private static boolean deadAfter(String partId, double hp) {
        // 新身体的这个部位挨这么多伤害以后死没死。
        var store = new InMemoryBodyStore(List.of(body()), List.of());
        commit(handler(store), store, "hit-" + partId, damage(HealthTarget.newBuilder().setPartId(partId).build(), hp));
        return current(store).vitality().dead();
    }

    @Test
    public void damageKindsAffectDifferentLocalLayersWithoutDuplicatingOverallHp() {
        // 每类伤害均走真实模板、Human 策略与框架事务，比较可见结果而不是复刻分配公式。
        BodySnapshot initial = body();
        var bodies = new EnumMap<DamageKind, BodySnapshot>(DamageKind.class);
        List<DamageKind> kinds = List.of(DamageKind.BLUNT, DamageKind.CUTTING, DamageKind.PIERCING,
                DamageKind.HEAT, DamageKind.COLD, DamageKind.ELECTRIC, DamageKind.CORROSIVE, DamageKind.TOXIC);
        HealthTarget chest = HealthTarget.newBuilder().setPartId("chest").build();
        for (DamageKind kind : kinds) {
            var store = new InMemoryBodyStore(List.of(initial), List.of());
            var command = damage(chest, 4);
            command.setDamageBody(command.getDamageBody().toBuilder().setKind(kind));
            commit(handler(store), store, "typed", command);
            BodySnapshot hurt = current(store);
            bodies.put(kind, hurt);
            assertEquals(4, initial.partStates().stream().mapToDouble(part -> part.hp()).sum()
                    - hurt.partStates().stream().mapToDouble(part -> part.hp()).sum(), 1e-9);
            assertFalse(hurt.vitality().dead());
            assertEquals(initial.totalQi(), hurt.totalQi(), 0);
            assertEquals(tissueHp(initial, "left_biceps_brachii"), tissueHp(hurt, "left_biceps_brachii"), 0);
        }

        // 钝击偏骨与肌肉，切割偏皮肤；穿刺、电击和毒性比浅表热伤更容易损害器官。
        assertTrue(tissueHp(bodies.get(DamageKind.CUTTING), "chest_skin")
                < tissueHp(bodies.get(DamageKind.BLUNT), "chest_skin"));
        assertTrue(tissueHp(bodies.get(DamageKind.BLUNT), "bone_sternum")
                < tissueHp(bodies.get(DamageKind.CUTTING), "bone_sternum"));
        assertEquals(tissueHp(initial, "bone_sternum"), tissueHp(bodies.get(DamageKind.CUTTING), "bone_sternum"), 0);
        assertTrue(organHp(bodies.get(DamageKind.PIERCING), "left_lung")
                < organHp(bodies.get(DamageKind.CUTTING), "left_lung"));
        assertTrue(organHp(bodies.get(DamageKind.ELECTRIC), "heart")
                < organHp(bodies.get(DamageKind.HEAT), "heart"));
        assertTrue(tissueHp(bodies.get(DamageKind.COLD), "left_pectoralis_major")
                < tissueHp(bodies.get(DamageKind.HEAT), "left_pectoralis_major"));
        assertTrue(tissueHp(bodies.get(DamageKind.CORROSIVE), "chest_skin")
                < tissueHp(bodies.get(DamageKind.HEAT), "chest_skin"));
        assertEquals(tissueHp(initial, "chest_skin"), tissueHp(bodies.get(DamageKind.TOXIC), "chest_skin"), 0);
        assertTrue(organHp(bodies.get(DamageKind.TOXIC), "left_lung") < organHp(initial, "left_lung"));

        // 四肢缺少内脏时只重分配给当地组织，不能把穿刺分额暗中转给肺或肝。
        var limbStore = new InMemoryBodyStore(List.of(initial), List.of());
        var limb = damage(HealthTarget.newBuilder().setPartId("left_upper_arm").build(), 1);
        limb.setDamageBody(limb.getDamageBody().toBuilder().setKind(DamageKind.PIERCING));
        commit(handler(limbStore), limbStore, "limb", limb);
        assertEquals(initial.organStates(), current(limbStore).organStates());

        // 未指定部位也走同一人体策略；随机选点和局部反应一起固定在回执中。
        var randomStore = new InMemoryBodyStore(List.of(initial), List.of());
        var random = damage(chest, 1);
        random.setDamageBody(random.getDamageBody().toBuilder().clearHit().setKind(DamageKind.BLUNT));
        commit(handler(randomStore), randomStore, "random", random);
        assertTrue(randomStore.receipts().get(0).getHealth().getDamageResolution().getLosses(0).getTarget().hasPartId());
        assertEquals(1, initial.partStates().stream().mapToDouble(part -> part.hp()).sum()
                - current(randomStore).partStates().stream().mapToDouble(part -> part.hp()).sum(), 1e-9);
    }

    @Test
    public void organShareLiftsTheOrganLayerAndKeepsTheOtherLayersInProportion() {
        // 透劲把器官那一份抬到给定份额，皮、肌肉、骨按原来钝击的 .10 / .35 / .45 分剩下的；不写份额照旧。
        assertLayers(layers("chest", Optional.empty()), 0.9, 3.15, 4.05, 0.9);
        assertLayers(layers("chest", Optional.of(0.6)), 0.4, 1.4, 1.8, 5.4);
        assertLayers(layers("chest", Optional.of(0.9)), 0.1, 0.35, 0.45, 8.1);
        // 上臂没有器官：份额不起作用，照钝击原比例在当地的皮、肌肉、骨之间分完，不凭空少掉。
        assertLayers(layers("left_upper_arm", Optional.of(0.6)), 1.0, 3.5, 4.5, 0);
    }

    private static double[] layers(String partId, Optional<Double> organShare) {
        // 打这个部位一下钝击，从回执里按层合计：皮、肌肉、骨、器官。
        BodySnapshot initial = body();
        var store = new InMemoryBodyStore(List.of(initial), List.of());
        var command = damage(HealthTarget.newBuilder().setPartId(partId).build(), LAYERED_HP);
        var blunt = command.getDamageBody().toBuilder().setKind(DamageKind.BLUNT);
        organShare.ifPresent(blunt::setOrganShare);
        commit(handler(store), store, "layers", command.setDamageBody(blunt));
        var kinds = new java.util.HashMap<String, String>();
        BodyProtobuf.toMessage(initial).getStructure().getTissuesList()
                .forEach(tissue -> kinds.put(tissue.getId(), tissue.getKind()));
        double[] totals = new double[LAYER_KINDS.size() + 1];
        for (HpLoss loss : store.receipts().get(0).getHealth().getDamageResolution().getLossesList()) {
            if (loss.getTarget().hasOrganId()) {
                totals[LAYER_KINDS.size()] += loss.getHp();
            } else if (loss.getTarget().hasTissueId()) {
                totals[LAYER_KINDS.indexOf(kinds.get(loss.getTarget().getTissueId()))] += loss.getHp();
            }
        }
        return totals;
    }

    private static void assertLayers(double[] actual, double skin, double muscle, double bone, double organ) {
        // 四层各自的合计都要对上。
        assertArrayEquals(new double[] {skin, muscle, bone, organ}, actual, 1e-9);
    }

    private static double tissueHp(BodySnapshot body, String id) {
        // 断言读取实际账户，不从所属部位或展示模型反推局部 HP。
        return body.tissueStates().stream().filter(tissue -> tissue.id().value().equals(id))
                .findFirst().orElseThrow().hp();
    }

    private static double organHp(BodySnapshot body, String id) {
        // 器官保持独立账户，损伤后的加工失能由框架既有规则消费。
        return body.organStates().stream().filter(organ -> organ.id().value().equals(id))
                .findFirst().orElseThrow().hp();
    }

    private static BodySnapshot body() {
        // 内容与出生候选均经过正式 Protobuf 往返，不手建另一套人体构型。
        var template = AddonProtobuf.decodeBundle(HumanContent.payload()).getTemplates(0);
        var time = BodyMessages.TimeCursor.newBuilder().setDomain("test:world").setEpoch("health")
                .setElapsedMillis(0).build();
        return BodyProtobuf.decodeSnapshot(HumanBirth.candidate(template, "health-human", time));
    }

    private static BodyCommandHandler<String> handler(InMemoryBodyStore store) {
        // 宿主显式装配人体裁决；健康命令仍使用框架的权限、时间和事务校验。
        return new BodyCommandHandler<>((caller, command) -> Optional.of(caller),
                (caller, command, body) -> true,
                (caller, body) -> TimeAdvancePlan.newBuilder().setTarget(BodyProtobuf.toTime(body.settledAt()))
                        .setMode(TimeAdvanceMode.ACTIVE).setBiologicalSecondsPerSimulationSecond(0).build(), store,
                (caller, receipt, before, after) -> { /* 测试直接验证提交快照。 */ },
                new OrganRecipeCatalog(List.of()), (caller, body, time) -> Optional.empty(),
                new ActionCatalog(List.of()), new MeridianOpeningCatalog(List.of()), caller -> false, new HumanDamage());
    }

    @Test
    public void wholeHitsAfterNaturalHealingAreCommitted() {
        // 0.1.1.6 发布包上被拒过的几串：自然回血把左手停在整数差一点，再挨整数的一下。
        double[][] cases = {{3.999999999999999, 4}, {2.999999999999999, 3}, {3.9999999999999982, 4},
                {6.999999999999999, 7}, {5.999999999999999, 6}, {6.999999999999998, 7}};
        for (double[] hit : cases) {
            var worn = BodyProtobuf.toMessage(body()).toBuilder();
            for (int index = 0; index < worn.getPartStatesCount(); index++) {
                if (worn.getPartStates(index).getId().equals("left_hand")) {
                    worn.setPartStates(index, worn.getPartStates(index).toBuilder().setHp(hit[0]));
                }
            }
            var store = new InMemoryBodyStore(List.of(BodyProtobuf.fromMessage(worn.build())), List.of());
            commit(handler(store), store, "whole-hit", BodyCommand.newBuilder().setDamageBody(DamageBody.newBuilder()
                    .setSourceId("test:attack").setDamageType("minecraft:mob_attack").setKind(DamageKind.BLUNT)
                    .setHit(HealthTarget.newBuilder().setPartId("left_hand")).setDamageHp(hit[1])));
        }
    }

    private static BodyCommand.Builder damage(HealthTarget target, double hp) {
        // 使用自定义分类验证精确目标的独立 HP；分层反应由另一条整体流程覆盖。
        return BodyCommand.newBuilder().setDamageBody(DamageBody.newBuilder().setSourceId("test:attack")
                .setDamageType("test:direct").setKind(DamageKind.CUSTOM).setHit(target).setDamageHp(hp));
    }

    private static BodySnapshot current(InMemoryBodyStore store) {
        // 每次读取唯一权威账本，避免测试误用之前的快照。
        return store.find(new BodyId("health-human")).orElseThrow();
    }

    private static void commit(BodyCommandHandler<String> handler, InMemoryBodyStore store,
                               String id, BodyCommand.Builder command) {
        // 正式可信入口回传成功才继续断言，不把无异常视为已执行。
        var request = RequestEnvelope.newBuilder().setProtocolVersion(1).setRequestId(id)
                .setBodyCommand(command.setBodyId("health-human").setExpectedRevision(current(store).revision())).build();
        var response = MeridianProtocol.decodeResponse(handler.handleHealthEffect("test-host", MeridianProtocol.encodeRequest(request)));
        assertTrue(response.toString(), response.hasCommandCommitted());
    }
}
