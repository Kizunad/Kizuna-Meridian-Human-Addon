package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.meridian.human.fabric.HumanWhetstone;
import dev.kizuna.meridian.human.server.HumanWhetstoneRules;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/** 磨过的兵器在说明里多一句叙事的话，按磨过几次分三档，不出次数和百分比。 */
public final class HumanWhetstoneClient implements ClientModInitializer {
    private static final String PREFIX = "tooltip.meridian_human_host.sharpened.";

    @Override
    public void onInitializeClient() {
        ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> {
            int count = HumanWhetstone.sharpened(stack);
            if (count <= 0) {
                return;
            }
            lines.add(Component.translatable(PREFIX + tier(count)).withStyle(ChatFormatting.GRAY));
        });
    }

    private static String tier(int count) {
        // 磨不动那一档跟服务端配置的上限走；其余前一半算「磨过」，后一半算「磨薄」。
        var rules = HumanWhetstoneRules.configured();
        if (rules.exhausted(count)) {
            return "worn";
        }
        if (rules.exhausted(count * 2)) {
            return "thin";
        }
        return "light";
    }
}
