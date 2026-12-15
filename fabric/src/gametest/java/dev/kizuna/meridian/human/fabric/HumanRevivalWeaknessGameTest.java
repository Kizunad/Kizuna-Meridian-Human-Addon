package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.ChatFormatting;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 复活后的虚弱：聊天栏一句虚弱提示（每次一句、取自这套句子、连着两次不重样），
 * 以及死线不改的现状（用户 12-04 定）：复活回到一成，再挨一下小伤就死。
 */
public final class HumanRevivalWeaknessGameTest {
    private static final int SETTLE_TICKS = 2;
    private static final String TEST_TAG = "meridian_test.revival_pool";
    private static final String TEST_LINE = "message.meridian_human_test.revival.weak.only_for_tagged";
    private static final long MILLIS_PER_TICK = 50;
    private static final double SMALL_HIT_HP = 1;

    /**
     * 每个玩家实体抽句那一刻身上记着的上一句。抽句时先问各组专属句的条件、再读上一句，条件里看到的就是它读到的。
     * 重生的新实体沿用旧编号、按编号判等，所以按对象身份记。
     */
    private static final Map<ServerPlayer, String> SEEN = Collections.synchronizedMap(new IdentityHashMap<>());

    private static final String NONE = "<空>";
    /** 复活换实体那几步里各处读到的上一句，失败时写进消息，查「没带过来」卡在哪一步。 */
    private static final List<String> TRAIL = Collections.synchronizedList(new java.util.ArrayList<>());

    static {
        net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.COPY_FROM.register((old, fresh, alive) ->
                TRAIL.add("COPY_FROM 旧=" + old.getAttached(HumanRevivalLines.LAST) + " 新=" + fresh.getAttached(
                        HumanRevivalLines.LAST) + " alive=" + alive));
        net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents.AFTER_RESPAWN.register((old, fresh, alive) ->
                TRAIL.add("AFTER_RESPAWN 旧=" + old.getAttached(HumanRevivalLines.LAST) + " 新=" + fresh.getAttached(
                        HumanRevivalLines.LAST) + " 同一对象=" + (old == fresh)));
        // 出身专属句的登记入口：只给带测试标签的玩家。
        HumanRevivalLines.register(player -> {
            if (!SEEN.containsKey(player)) {
                var read = player.getAttached(HumanRevivalLines.LAST);
                SEEN.put(player, read == null ? NONE : read);
            }
            return player.entityTags().contains(TEST_TAG);
        }, List.of(TEST_LINE));
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void eachRevivalSaysOneWeaknessLineAndNeverTheSameTwiceInARow(GameTestHelper context) {
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            fixture.player.setGameMode(GameType.SURVIVAL);
            ServerPlayer revived = HumanRevivalGameTest.killAndRespawn(context, fixture);
            var first = lines(fixture);
            context.assertTrue(first.size() == 1, "第一次复活后虚弱提示不是一句：" + first.size());
            var firstKey = key(first.getFirst());
            context.assertTrue(HumanRevivalLines.GENERIC.contains(firstKey), "没带标签却抽到了专属句：" + firstKey);
            var style = first.getFirst().content().getStyle();
            context.assertTrue(style.getColor() != null && style.getColor().equals(
                    net.minecraft.network.chat.TextColor.fromLegacyFormat(ChatFormatting.GRAY)) && style.isItalic(),
                    "虚弱提示的样式和剧情旁白不一致");
            context.assertTrue(firstKey.equals(revived.getAttached(HumanRevivalLines.LAST)), "上一句没有记在玩家身上");
            revived.addTag(TEST_TAG);
            context.assertTrue(HumanRevivalLines.candidates(revived).contains(TEST_LINE), "专属句没进候选");
            context.runAfterDelay(SETTLE_TICKS, () -> {
                ServerPlayer again = HumanRevivalGameTest.killAndRespawn(context, fixture, revived);
                var both = lines(fixture);
                context.assertTrue(both.size() == 2, "第二次复活后虚弱提示不是又一句：" + both.size());
                var secondKey = key(both.getLast());
                // 只比两句是否相同，上一句没带过来时也要碰巧才红；直接核抽第二句时读到的就是第一句。
                context.assertTrue(firstKey.equals(SEEN.get(again)),
                        "抽第二句时身上记着的上一句是 " + (SEEN.containsKey(again) ? SEEN.get(again) : "（这个实体没被问过条件）")
                                + "，应为 " + firstKey + "；经过：" + TRAIL);
                context.assertTrue(HumanRevivalLines.candidates(again).contains(secondKey), "第二句不在这套句子里");
                context.assertTrue(!secondKey.equals(firstKey), "连着两次抽到同一句：" + secondKey);
                fixture.close();
                context.succeed();
            });
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void afterRevivalOneSmallHitKills(GameTestHelper context) {
        // 现状照旧（死线不改）：复活后各处回到一成，全身合计低于两成，再挨一点小伤就判死。
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            fixture.player.setGameMode(GameType.SURVIVAL);
            ServerPlayer revived = HumanRevivalGameTest.killAndRespawn(context, fixture);
            context.runAfterDelay(SETTLE_TICKS, () -> {
                try (fixture) {
                    long now = revived.level().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
                    fixture.body().settle(now);
                    context.assertTrue(!fixture.body().snapshot().vitality().dead(), "复活后还是死的");
                    var damage = DamageBody.newBuilder()
                            .setSourceId("human_test:small_hit")
                            .setDamageType("human_test:small_hit")
                            .setKind(DamageKind.CUSTOM)
                            .setHit(HealthTarget.newBuilder().setPartId("left_hand").build())
                            .setDamageHp(SMALL_HIT_HP)
                            .build();
                    var request = RequestEnvelope.newBuilder()
                            .setProtocolVersion(1)
                            .setRequestId(UUID.randomUUID().toString())
                            .setBodyCommand(BodyCommand.newBuilder()
                                    .setBodyId(revived.getStringUUID())
                                    .setExpectedRevision(fixture.body().snapshot().revision())
                                    .setDamageBody(damage))
                            .build();
                    var result = fixture.body().applyHealth(now, request);
                    context.assertTrue(result.hasCommandCommitted(), "小伤没有提交：" + result);
                    context.assertTrue(fixture.body().snapshot().vitality().dead(),
                            "复活后挨一下小伤没有判死，现状变了，虚弱提示的说法要跟着改");
                    context.succeed();
                }
            });
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    private static List<ClientboundSystemChatPacket> lines(HumanTechniqueTestPlayer fixture) {
        // 只数聊天栏里取自虚弱句子的系统消息。
        return fixture.connection.packets().stream()
                .filter(packet -> packet instanceof ClientboundSystemChatPacket chat && !chat.overlay())
                .map(ClientboundSystemChatPacket.class::cast)
                .filter(chat -> key(chat).startsWith(HumanRevivalLines.PREFIX) || key(chat).equals(TEST_LINE))
                .toList();
    }

    private static String key(ClientboundSystemChatPacket chat) {
        return chat.content().getContents() instanceof TranslatableContents translated ? translated.getKey() : "";
    }
}
