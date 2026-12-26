package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.fabric.HumanWornArmsTable.Form;
import dev.kizuna.meridian.human.fabric.HumanWornArmsTable.Spec;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LimbStrike;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/**
 * 穿在手脚上的兵器（拳套、指套、爪、护腿铁靴）：手空着照样出招，按类别给空手招式加书级伤害、破甲，用一次磨一次。
 * 数值来自 {@code data/<命名空间>/worn_arms/<物品>.json}（见 {@link HumanWornArmsTable}）；身上穿了哪几件由
 * {@link #registerReader} 登记的读取器给出，脚部装备栏由本类自己读。加的伤害在肌肉系数之前，力气小的人加得也少。
 */
public final class HumanWornArms {
    /** 破甲不论怎么叠，对方局部护甲至少还剩这么多；招式自己写得更低的照招式。 */
    static final double MINIMUM_ARMOR_MULTIPLIER = 0.2;
    static final Identifier ARMOR_DISCOUNT =
            Identifier.fromNamespaceAndPath("meridian_human", "worn_arms_armor_discount");
    private static final Logger LOGGER = LoggerFactory.getLogger("meridian_human");
    private static final String DIRECTORY = "worn_arms";
    private static final String JSON_SUFFIX = ".json";
    private static final TagKey<DamageType> FINGER = form("finger");
    private static final TagKey<DamageType> CLAW = form("claw");
    /** 肘、膝、擒拿、摔：用不上手脚上的兵器。 */
    private static final TagKey<DamageType> UNARMED_ONLY = form("none");
    private static final Set<Form> HANDS = EnumSet.of(Form.FIST, Form.FINGER, Form.CLAW);
    private static final List<Reader> READERS = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<Piercing> PIERCING = new ThreadLocal<>();
    private static final ThreadLocal<PlainAttack> PLAIN = new ThreadLocal<>();
    private static volatile Map<Identifier, Spec> specs = Map.of();

    private HumanWornArms() {
        // 表随数据包重载整体替换，结算范围只活在一次调用里。
    }

    static void initialize() {
        ResourceLoader.get(PackType.SERVER_DATA).registerReloadListener(
                Identifier.fromNamespaceAndPath("meridian_human", DIRECTORY), new Listener());
        registerReader(HumanWornArms::feet);
        VanillaDamageFabric.registerPartArmorModifier((entity, partId, slot, stack) -> armorMultiplier(entity));
    }

    /** 登记一处能穿这类兵器的地方；玩家和生物走同一个口子，读不到就给空表。 */
    public static void registerReader(Reader reader) {
        READERS.add(Objects.requireNonNull(reader));
    }

    private static List<Piece> feet(LivingEntity entity) {
        // 生物不磨鞋，和腿法对普通靴子的处理一样；创造模式不磨由原版入口判断。
        ItemStack boots = entity.getItemBySlot(EquipmentSlot.FEET);
        return List.of(new Piece(boots, cost -> {
            if (entity instanceof Player) {
                boots.hurtAndBreak(cost, entity, EquipmentSlot.FEET);
            }
        }));
    }

    /** 这一式用得上的那件；一件都没有时加伤为 0、不破甲、磨损什么也不做。 */
    static Worn forStrike(LivingEntity actor, LimbStrike strike, DamageSource source) {
        // 咬、顶撞用的是头，手脚上的兵器帮不上，也不磨。
        if (source.is(UNARMED_ONLY) || strike.getLimbCase() == LimbStrike.LimbCase.HEAD) {
            return Worn.NONE;
        }
        if (strike.getLimbCase() == LimbStrike.LimbCase.LEG) {
            return strongest(actor, EnumSet.of(Form.LEG));
        }
        if (source.is(FINGER)) {
            return strongest(actor, EnumSet.of(Form.FINGER));
        }
        if (source.is(CLAW)) {
            return strongest(actor, EnumSet.of(Form.CLAW));
        }
        return strongest(actor, EnumSet.of(Form.FIST));
    }

    private static Worn strongest(LivingEntity actor, Set<Form> forms) {
        // 同类只取加伤最多的一件，不叠；碎了的、没登记数据的不算。
        Map<Identifier, Spec> current = specs;
        if (current.isEmpty()) {
            return Worn.NONE;
        }
        return READERS.stream().flatMap(reader -> reader.worn(actor).stream())
                .filter(piece -> !piece.stack().isEmpty())
                .flatMap(piece -> Optional.ofNullable(current.get(BuiltInRegistries.ITEM.getKey(
                        piece.stack().getItem()))).map(spec -> new Worn(Optional.of(piece), spec)).stream())
                .filter(worn -> forms.contains(worn.spec().form()))
                .max(Comparator.comparingDouble(worn -> worn.spec().damage()))
                .orElse(Worn.NONE);
    }

    /** 结算一下伤害，期间目标的局部护甲按这件兵器打折；techniqueMultiplier 是招式自己带的护甲倍数，没有写 1。 */
    static boolean pierce(LivingEntity target, Worn worn, double techniqueMultiplier, BooleanSupplier damage) {
        double multiplier = remaining(techniqueMultiplier, worn.spec().armorMultiplier());
        if (multiplier == 1) {
            return damage.getAsBoolean();
        }
        if (VanillaDamageFabric.inspectBody(target).isEmpty()) {
            return HumanDirectStrikes.discounted(target, ARMOR_DISCOUNT, multiplier, damage);
        }
        Piercing outer = PIERCING.get();
        PIERCING.set(new Piercing(target, multiplier));
        try {
            return damage.getAsBoolean();
        } finally {
            restore(PIERCING, outer);
        }
    }

    static double remaining(double technique, double worn) {
        // 返回兵器这一层该乘多少，使两层乘起来不低于下限；招式自己已经低于下限时兵器不再加。
        if (worn >= 1 || technique <= MINIMUM_ARMOR_MULTIPLIER) {
            return 1;
        }
        return Math.max(technique * worn, MINIMUM_ARMOR_MULTIPLIER) / technique;
    }

    private static double armorMultiplier(LivingEntity entity) {
        // 只对正在挨这一下的人生效；结算里连带伤到别人（反伤、溅射）照完整护甲算。
        Piercing piercing = PIERCING.get();
        return piercing != null && piercing.target() == entity ? piercing.multiplier() : 1;
    }

    /** 包住玩家一次普通左键；手里有东西、客户端预测和打的不是活物时原样放行。 */
    public static void plainAttack(Player player, Entity target, Runnable attack) {
        if (player.level().isClientSide() || !player.getMainHandItem().isEmpty()
                || !(target instanceof LivingEntity living)) {
            attack.run();
            return;
        }
        Worn worn = strongest(player, HANDS);
        PlainAttack outer = PLAIN.get();
        var plain = new PlainAttack(player, worn);
        PLAIN.set(plain);
        try {
            pierce(living, worn, 1 /* techniqueMultiplier */, () -> {
                attack.run();
                return plain.landed;
            });
        } finally {
            restore(PLAIN, outer);
        }
        if (plain.landed) {
            worn.wear();
        }
    }

    /** 普通左键空手多打的伤害；不在 {@link #plainAttack} 里时是 0。加在攻击力上，冷却没满照原版打折。 */
    public static double plainDamage(Player player) {
        PlainAttack plain = PLAIN.get();
        return plain != null && plain.player == player ? plain.worn.spec().damage() : 0;
    }

    /** 普通左键真的伤到人了，这一下才磨兵器。 */
    public static void plainLanded(Player player) {
        PlainAttack plain = PLAIN.get();
        if (plain != null && plain.player == player) {
            plain.landed = true;
        }
    }

    private static <T> void restore(ThreadLocal<T> scope, T outer) {
        if (outer == null) {
            scope.remove();
        } else {
            scope.set(outer);
        }
    }

    private static TagKey<DamageType> form(String name) {
        return TagKey.create(Registries.DAMAGE_TYPE,
                Identifier.fromNamespaceAndPath("meridian_human", "hand_form/" + name));
    }

    /** 告诉本类某个人身上穿着哪几件；可以把没登记数据的也给出来。 */
    @FunctionalInterface
    public interface Reader {
        List<Piece> worn(LivingEntity entity);
    }

    /** 身上的一件；wear 收到要磨多少耐久，创造模式、生物不磨由提供方判断。 */
    public record Piece(ItemStack stack, IntConsumer wear) { }

    record Worn(Optional<Piece> piece, Spec spec) {
        static final Worn NONE = new Worn(Optional.empty(), new Spec(Form.FIST, 0, 1, 0));

        boolean present() {
            return piece.isPresent();
        }

        void wear() {
            if (spec.durabilityCost() > 0) {
                piece.ifPresent(worn -> worn.wear().accept(spec.durabilityCost()));
            }
        }
    }

    private record Piercing(LivingEntity target, double multiplier) { }

    private static final class PlainAttack {
        private final Player player;
        private final Worn worn;
        private boolean landed;

        private PlainAttack(Player player, Worn worn) {
            this.player = player;
            this.worn = worn;
        }
    }

    private static final class Listener implements ResourceManagerReloadListener {
        @Override
        public void onResourceManagerReload(ResourceManager manager) {
            // 一份写错只丢那一份并报文件名，不连累别的兵器，也不挡住开服。
            var loaded = new HashMap<Identifier, Spec>();
            manager.listResources(DIRECTORY, path -> path.getPath().endsWith(JSON_SUFFIX)).forEach((file, resource) -> {
                String path = file.getPath();
                String item = path.substring(DIRECTORY.length() + 1, path.length() - JSON_SUFFIX.length());
                try (BufferedReader reader = resource.openAsReader()) {
                    loaded.put(Identifier.fromNamespaceAndPath(file.getNamespace(), item),
                            HumanWornArmsTable.parse(file.toString(), reader.readAllAsString()));
                } catch (IOException | IllegalArgumentException failure) {
                    LOGGER.error("穿戴兵器数据没有读进来，这一件不加伤：{}", failure.getMessage());
                }
            });
            specs = Map.copyOf(loaded);
        }
    }
}
