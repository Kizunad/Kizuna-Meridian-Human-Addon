package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.HealthMessages;
import dev.kizuna.meridian.protocol.pb.MeridianMessages;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;

/** 宿主对象入口 handle 和字节入口 exchange：同一刻同一请求，回包逐字段相同；顺带量两种入口每次多少毫秒。 */
public final class HumanHostObjectGameTest {
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_human_test");
    private static final int BENCH_HITS = 24;
    private static final double BENCH_HP = 0.05;

    @GameTest(maxTicks = 100)
    public void objectAndByteEntriesGiveTheSameResponses(GameTestHelper context) {
        // 测试玩家的连接声明 body_view 等必需通道，否则 Human 会当场暂停身体。
        var testPlayer = new HumanTechniqueTestPlayer(context, java.util.UUID.randomUUID());
        LivingEntity entity = testPlayer.player;
        var host = new HumanHealthHost();
        // 查询：先走字节建身，再两种入口各问一次。
        HealthHostResponse first = bytes(host, inspect(entity, "inspect-0"));
        context.assertTrue(first.hasBody(), "Human 宿主应认领测试玩家：" + first);
        HealthHostResponse byteInspect = bytes(host, inspect(entity, "inspect-1"));
        HealthHostResponse objectInspect = host.handle(inspect(entity, "inspect-1"));
        context.assertTrue(byteInspect.equals(objectInspect), "查询：两种入口回包不同");

        // 伤害：对象入口提交一次，同一请求再走字节入口应拿回同一份回包（按请求号重放，不再扣第二次）。
        var body = objectInspect.getBody();
        HealthHostRequest hit = damage(entity, body, "hit-1", 1);
        HealthHostResponse objectHit = host.handle(hit);
        context.assertTrue(objectHit.hasBody() && objectHit.hasHealth(), "对象入口伤害没落账：" + objectHit);
        HealthHostResponse byteHit = bytes(host, hit);
        context.assertTrue(objectHit.equals(byteHit), "伤害：重放回包和首次不同");
        // 反过来：字节入口先提交，对象入口重放。
        HealthHostRequest second = damage(entity, objectHit.getBody(), "hit-2", 1);
        HealthHostResponse byteSecond = bytes(host, second);
        context.assertTrue(byteSecond.equals(host.handle(second)), "伤害：对象入口重放回包和字节首次不同");
        context.assertTrue(byteSecond.getBody().getRevision() == objectHit.getBody().getRevision() + 1,
                "两次伤害应各进一格版本");

        // 未绑定：不认领的身份两种入口都回 unbound。
        var stranger = HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId("stranger")
                .setSubjectId("not-a-uuid").setInspect(true).build();
        context.assertTrue(bytes(host, stranger).equals(host.handle(stranger)), "未绑定：两种入口回包不同");

        // 前后：同一实体交替打小伤害，各量 BENCH_HITS 次。
        var current = byteSecond.getBody();
        double[] byteMs = new double[BENCH_HITS];
        double[] objectMs = new double[BENCH_HITS];
        for (int index = 0; index < BENCH_HITS; index++) {
            long start = System.nanoTime();
            current = bytes(host, damage(entity, current, "bench-b-" + index, BENCH_HP)).getBody();
            byteMs[index] = (System.nanoTime() - start) / 1e6;
            start = System.nanoTime();
            current = host.handle(damage(entity, current, "bench-o-" + index, BENCH_HP)).getBody();
            objectMs[index] = (System.nanoTime() - start) / 1e6;
        }
        LOGGER.info("HOSTOBJ-BENCH human effect bytes[ms] median={} p90={} object[ms] median={} p90={}",
                percentile(byteMs, 50), percentile(byteMs, 90), percentile(objectMs, 50), percentile(objectMs, 90));
        testPlayer.close();
        context.succeed();
    }

    private static HealthHostResponse bytes(HumanHealthHost host, HealthHostRequest request) {
        return HealthHostProtobuf.decodeResponse(host.exchange(HealthHostProtobuf.encodeRequest(request)));
    }

    private static HealthHostRequest inspect(LivingEntity entity, String requestId) {
        return HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(requestId)
                .setSubjectId(entity.getStringUUID()).setInspect(true).build();
    }

    private static HealthHostRequest damage(LivingEntity entity, BodyMessages.BodySnapshot body, String requestId,
                                            double hp) {
        var command = MeridianMessages.BodyCommand.newBuilder().setBodyId(body.getId())
                .setExpectedRevision(body.getRevision())
                .setDamageBody(HealthMessages.DamageBody.newBuilder().setSourceId("gametest:hostobj")
                        .setDamageType("minecraft:mob_attack").setKind(HealthMessages.DamageKind.BLUNT)
                        .setHit(BodyMessages.HealthTarget.newBuilder().setPartId("chest")).setDamageHp(hp))
                .build();
        var effect = MeridianMessages.RequestEnvelope.newBuilder().setProtocolVersion(1).setRequestId(requestId)
                .setBodyCommand(command).build();
        return HealthHostRequest.newBuilder().setProtocolVersion(1).setRequestId(requestId)
                .setSubjectId(entity.getStringUUID()).setEffect(effect).build();
    }

    private static String percentile(double[] values, int percent) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, (int) Math.ceil(percent / 100.0 * sorted.length) - 1);
        return String.format("%.3f", sorted[Math.max(0, index)]);
    }
}
