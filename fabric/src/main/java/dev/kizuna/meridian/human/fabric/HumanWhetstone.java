package dev.kizuna.meridian.human.fabric;

import com.mojang.serialization.Codec;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.human.server.HumanWhetstoneRules;
import dev.kizuna.meridian.sounds.MeridianSounds;
import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.DoubleSupplier;
import net.fabricmc.fabric.api.creativetab.v1.CreativeModeTabEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * 磨石：副手拿磨石、主手拿带刃的兵器（标签 {@code meridian_human_host:sharpenable}），按住右键打磨，
 * 读满用掉一块磨石、补回一份耐久。每件兵器在物品上记磨过几次，越磨补得越少，磨满次数后磨不动（不耗磨石）。
 * 附属可以给自家兵器另登记基准比例（例如剧情的养父旧剑补四分之一），其余兵器用配置里的 base_ratio。
 */
public final class HumanWhetstone {
    public static final String NAMESPACE = "meridian_human_host";
    public static final TagKey<Item> SHARPENABLE = TagKey.create(Registries.ITEM,
            Identifier.fromNamespaceAndPath(NAMESPACE, "sharpenable"));
    /** 磨过几次；只在磨石读满时加一，铁砧修理不改它。 */
    public static final DataComponentType<Integer> SHARPENED = Registry.register(
            BuiltInRegistries.DATA_COMPONENT_TYPE, Identifier.fromNamespaceAndPath(NAMESPACE, "sharpened"),
            DataComponentType.<Integer>builder().persistent(Codec.intRange(0, Integer.MAX_VALUE))
                    .networkSynchronized(ByteBufCodecs.VAR_INT).build());
    public static final Item WHETSTONE = register();
    static final String GRIND_CLIP = "whetstone_grind";
    static final String SLIP_CLIP = "whetstone_slip";
    /** 打磨剪辑原长（tick）；读条比它长时放慢播，比它短时原速播、读满由 stop 收住。 */
    static final int GRIND_CLIP_TICKS = 48;
    private static final int SLIP_COOLDOWN_TICKS = 20;
    private static final int STROKE_TICKS = 12;
    /** 双臂参与打磨的肌肉：主手推刃，副手按石。 */
    private static final List<String> MUSCLES = List.of(
            "right_biceps_brachii", "right_triceps_brachii", "right_brachioradialis",
            "left_biceps_brachii", "left_triceps_brachii", "left_brachioradialis");
    private static final Map<Item, DoubleSupplier> BASES = new HashMap<>();
    private static final Map<UUID, Integer> USE_TICKS = new HashMap<>();

    private HumanWhetstone() {
        // 只有静态登记与调用。
    }

    static void initialize() {
        // 触发静态注册；放进原版「工具与实用物品」页。
        CreativeModeTabEvents.modifyOutputEvent(CreativeModeTabs.TOOLS_AND_UTILITIES)
                .register(output -> output.accept(WHETSTONE));
    }

    /**
     * 给某件兵器另定第一次打磨补回的比例（每次再按配置递减）。物品还须在 sharpenable 标签里；
     * 同一件只能登记一次，读数在每次打磨时取，附属可以接自己的配置。
     */
    public static void registerBase(Item item, DoubleSupplier base) {
        if (BASES.putIfAbsent(item, base) != null) {
            throw new IllegalStateException("磨石基准重复登记：" + BuiltInRegistries.ITEM.getKey(item));
        }
    }

    /** 这件兵器磨过几次。 */
    public static int sharpened(ItemStack stack) {
        return stack.getOrDefault(SHARPENED, 0);
    }

    private static Item register() {
        // 物品 ID 与图标、模型同名；最多叠 16 块。
        var key = ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(NAMESPACE, "whetstone"));
        return Registry.register(BuiltInRegistries.ITEM, key,
                new WhetstoneItem(new Item.Properties().setId(key).stacksTo(16)));
    }

    enum Outcome { START, SLIP, NONE }

    /** 右键副手磨石时判断：能磨就开始读条，磨不动就打滑，别的情况不接手。 */
    static Outcome begin(ServerPlayer player, InteractionHand hand) {
        var blade = player.getMainHandItem();
        if (hand != InteractionHand.OFF_HAND || !blade.is(SHARPENABLE) || !blade.isDamageableItem()
                || !blade.isDamaged()) {
            return Outcome.NONE;
        }
        var rules = HumanWhetstoneRules.configured();
        if (rules.exhausted(sharpened(blade))) {
            slip(player);
            return Outcome.SLIP;
        }
        int ticks = rules.useTicks(burstScale(player));
        USE_TICKS.put(player.getUUID(), ticks);
        float rate = Math.min(1f, (float) GRIND_CLIP_TICKS / ticks);
        ServerPlayerAnimations.playFrom(player, GRIND_CLIP, player.level().getGameTime(), rate);
        return Outcome.START;
    }

    /** 这名玩家这次读条的长度；没有在磨时按常人身体算。 */
    static int useTicks(UUID player) {
        return USE_TICKS.getOrDefault(player, HumanWhetstoneRules.configured().useTicks(1));
    }

    /** 读条中途：每推一刀响一声、迸几点火星。 */
    static void stroke(ServerPlayer player, int usedTicks) {
        if (usedTicks % STROKE_TICKS != STROKE_TICKS / 2) {
            return;
        }
        var level = (ServerLevel) player.level();
        var at = player.getEyePosition().add(player.getLookAngle().scale(0.6)).add(0, -0.45, 0);
        level.playSound(null, at.x, at.y, at.z, MeridianSounds.get("weapon.whetstone"), SoundSource.PLAYERS, 0.5f,
                0.95f + player.getRandom().nextFloat() * 0.1f);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, at.x, at.y, at.z, 3, 0.08, 0.04, 0.08, 0.02);
    }

    /**
     * 读满：主手仍是那把能磨的兵器才补耐久、记次数；返回是否用掉磨石。
     * 中途换了主手、兵器已满耐久或已磨不动都不补也不耗。
     */
    static boolean finish(ServerPlayer player) {
        USE_TICKS.remove(player.getUUID());
        ServerPlayerAnimations.stop(player, GRIND_CLIP);
        var blade = player.getMainHandItem();
        if (!blade.is(SHARPENABLE) || !blade.isDamageableItem()) {
            return false;
        }
        var rules = HumanWhetstoneRules.configured();
        int count = sharpened(blade);
        int repair = rules.repair(base(blade), count, blade.getMaxDamage(), blade.getDamageValue());
        if (repair <= 0) {
            return false;
        }
        blade.setDamageValue(blade.getDamageValue() - repair);
        blade.set(SHARPENED, count + 1);
        var at = player.position();
        player.level().playSound(null, at.x, at.y + 1, at.z,
                MeridianSounds.get("weapon.whetstone.done"), SoundSource.PLAYERS,
                0.6f, 1);
        return true;
    }

    /** 中途松手：收动作，不补也不耗。 */
    static void release(ServerPlayer player) {
        USE_TICKS.remove(player.getUUID());
        ServerPlayerAnimations.stop(player, GRIND_CLIP);
    }

    static void forget(UUID player) {
        USE_TICKS.remove(player);
    }

    private static void slip(ServerPlayer player) {
        // 磨不动：石头在刃上打滑一下，火星稀少，声音发闷；磨石短暂不能再用，免得连点刷声音。
        ServerPlayerAnimations.play(player, SLIP_CLIP);
        player.getCooldowns().addCooldown(WHETSTONE.getDefaultInstance(), SLIP_COOLDOWN_TICKS);
        var level = (ServerLevel) player.level();
        var at = player.getEyePosition().add(player.getLookAngle().scale(0.6)).add(0, -0.45, 0);
        level.playSound(null, at.x, at.y, at.z,
                MeridianSounds.get("weapon.whetstone.slip"), SoundSource.PLAYERS, 0.5f, 1);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, at.x, at.y, at.z, 1, 0.04, 0.02, 0.04, 0.0);
    }

    private static double base(ItemStack blade) {
        // 附属登记的兵器用它自己的基准，其余用配置。
        var supplier = BASES.get(blade.getItem());
        if (supplier == null) {
            return HumanWhetstoneRules.configured().baseRatio();
        }
        return supplier.getAsDouble();
    }

    private static double burstScale(ServerPlayer player) {
        // 双臂参与肌肉此刻爆发 ÷ 基础爆发的平均值；没有身体或这些肌肉都没了时按常人算。
        var body = Optional.ofNullable(HumanTechniqueHost.effectBody(player.getUUID()))
                .map(HumanPlayerBody::snapshot);
        if (body.isEmpty()) {
            return 1;
        }
        double sum = 0;
        int count = 0;
        for (var definition : body.get().structure().tissues()) {
            if (!MUSCLES.contains(definition.id().value()) || definition.capacity().burstWatts() <= 0) {
                continue;
            }
            Anatomy.TissueCapacity now = TissueCapabilities.available(body.get(), definition.id());
            sum += now.burstWatts() / definition.capacity().burstWatts();
            count++;
        }
        if (count == 0) {
            return 1;
        }
        return sum / count;
    }
}
