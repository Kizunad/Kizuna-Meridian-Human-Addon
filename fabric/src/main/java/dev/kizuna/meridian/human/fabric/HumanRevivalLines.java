package dev.kizuna.meridian.human.fabric;

import com.mojang.serialization.Codec;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;

/**
 * 复活那一刻往聊天栏说一句「你现在虚得厉害」（用户 12-04 定）。通用的句子在这里，出身专属的由出身所在的附属登记，
 * 和通用句混在一起随机抽；同一名玩家连着两次不抽到同一句。上一句记在玩家身上，重生、重登都带着。
 * 样式和剧情旁白一致：灰色斜体。
 */
public final class HumanRevivalLines {
    static final String PREFIX = "message.meridian_human_host.revival.weak.";
    static final int GENERIC_COUNT = 16;
    static final List<String> GENERIC = generic();
    /** 上一次说的那句的语言键。 */
    static final AttachmentType<String> LAST = AttachmentRegistry.create(
            Identifier.fromNamespaceAndPath("meridian_human_host", "revival_line"),
            builder -> builder.persistent(Codec.STRING).copyOnDeath());
    private static final List<Pool> POOLS = new CopyOnWriteArrayList<>();

    private record Pool(Predicate<ServerPlayer> applies, List<String> keys) { }

    private HumanRevivalLines() {
        // 只有静态入口。
    }

    /**
     * 登记一组只给某类玩家的句子（例如某个出身）。applies 在复活那一刻判断；keys 是语言键，由登记的附属自己提供译文。
     */
    public static void register(Predicate<ServerPlayer> applies, List<String> keys) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("复活提示登记了空的一组句子");
        }
        POOLS.add(new Pool(applies, List.copyOf(keys)));
    }

    /** 这名玩家此刻能抽到的全部句子：通用句加上对得上的专属句。 */
    public static List<String> candidates(ServerPlayer player) {
        var all = new ArrayList<>(GENERIC);
        for (var pool : POOLS) {
            if (pool.applies().test(player)) {
                all.addAll(pool.keys());
            }
        }
        return all;
    }

    /** 抽一句发到聊天栏，避开上一次说的那句，并记下这一句。 */
    static void say(ServerPlayer player) {
        var pool = candidates(player);
        String last = player.getAttached(LAST);
        if (last != null && pool.size() > 1) {
            pool.remove(last);
        }
        String key = pool.get(player.getRandom().nextInt(pool.size()));
        player.setAttached(LAST, key);
        player.sendSystemMessage(Component.translatable(key).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
    }

    private static List<String> generic() {
        var keys = new ArrayList<String>();
        for (int index = 1; index <= GENERIC_COUNT; index++) {
            keys.add(PREFIX + index);
        }
        return List.copyOf(keys);
    }
}
