package dev.kizuna.meridian.human.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.Locale;
import java.util.Set;

/** 穿戴兵器的一份物品数据 {@code data/<命名空间>/worn_arms/<物品>.json}：只解析和校验，不认识物品和世界。 */
final class HumanWornArmsTable {
    private static final String FORM = "form";
    private static final String DAMAGE = "damage";
    private static final String ARMOR_MULTIPLIER = "armor_multiplier";
    private static final String DURABILITY_COST = "durability_cost";
    private static final Set<String> FIELDS = Set.of(FORM, DAMAGE, ARMOR_MULTIPLIER, DURABILITY_COST);

    private HumanWornArmsTable() {
        // 只有静态解析。
    }

    static Spec parse(String file, String json) {
        // 四项都要写，多写少写都报文件名，免得拼错的字段悄悄不生效。
        try {
            JsonObject object = JsonParser.parseString(json).getAsJsonObject();
            require(object.keySet().equals(FIELDS), "字段应当正好是 " + FIELDS + "，实际 " + object.keySet());
            Form form = Form.valueOf(object.get(FORM).getAsString().toUpperCase(Locale.ROOT));
            return new Spec(form, object.get(DAMAGE).getAsDouble(), object.get(ARMOR_MULTIPLIER).getAsDouble(),
                    object.get(DURABILITY_COST).getAsBigDecimal().intValueExact());
        } catch (IllegalArgumentException | JsonParseException | IllegalStateException | ArithmeticException
                 | UnsupportedOperationException failure) {
            throw new IllegalArgumentException("穿戴兵器数据 " + file + " 不合格：" + failure.getMessage(), failure);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    /** 这件兵器加在哪一类空手招式上。 */
    enum Form { FIST, FINGER, CLAW, LEG }

    /** 加多少书级伤害、对方局部护甲乘几（1 不破甲）、每式末击磨多少耐久。 */
    record Spec(Form form, double damage, double armorMultiplier, int durabilityCost) {
        Spec {
            require(Double.isFinite(damage) && damage >= 0, DAMAGE + " 要是非负有限数");
            require(armorMultiplier >= 0 && armorMultiplier <= 1, ARMOR_MULTIPLIER + " 要在 0 到 1 之间");
            require(durabilityCost >= 0, DURABILITY_COST + " 不能是负数");
        }
    }
}
