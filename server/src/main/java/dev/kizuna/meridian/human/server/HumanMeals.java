package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.BodyGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.DailyShares;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthSource;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetAddonProgress;

import java.util.Map;
import java.util.Optional;

/**
 * 饮食长身体。吃完一样东西走两路，都查成长配置的 [methods]：
 * 杂食（练法 {@link #VARIED_DIET}，来源训练）——当天每样没记过的食物记一份，练脾；
 * 长身体的食物（键就是物品 ID，来源食物）——这样食物给它对应的部位记一份。
 * 每日封顶在 [meals]。脾的进食收益由 {@link #digestion} 读出，宿主按它多给饱和度。
 */
public final class HumanMeals {
    public static final String VARIED_DIET = "meridian_human:varied_diet";
    private static final GrowthTarget DIGESTION = GrowthTarget.newBuilder().setOrgan(OrganGrowth.newBuilder()
            .setOrganId("spleen").setStat(OrganStat.ORGAN_DIGESTION)).build();
    /** 吃东西不看累不累，所以不按疲劳打折；伤处照样不长。 */
    private static final HumanTraining.Readiness RESTED = new HumanTraining.Readiness(Map.of(), Map.of());

    private HumanMeals() {
        // 只有静态入口。
    }

    /** 脾练出来的进食收益比例（0.1 = 同样的食物多一成饱和度）；没练过为 0。 */
    public static double digestion(BodySnapshot body) {
        return HumanGrowth.total(HumanGrowth.read(body), DIGESTION);
    }

    /** 吃完一样东西：两路合成一条进度命令；都没记上（封顶、吃过、伤着）时返回空。day 是游戏日号。 */
    public static Optional<SetAddonProgress> eat(BodySnapshot body, String foodId, long day, HumanGrowthRules rules) {
        BodyGrowth before = HumanGrowth.read(body);
        BodyGrowth settled = HumanGrowth.settle(before, HumanGrowth.now(body), rules);
        BodyGrowth after = nourish(body, vary(body, settled, foodId, day, rules), foodId, day, rules);
        return after.equals(settled) ? Optional.empty() : Optional.of(HumanGrowth.command(after));
    }

    private static BodyGrowth vary(BodySnapshot body, BodyGrowth growth, String foodId, long day,
                                   HumanGrowthRules rules) {
        // 当天吃过的同一样不再记，样数到顶也不再记；脾伤着这份不长，也不占当天的样数。
        var loads = HumanTraining.methodLoads(body, VARIED_DIET, rules, RESTED);
        DailyShares shares = today(growth, VARIED_DIET, day);
        if (loads.isEmpty() || shares.getCount() >= rules.meals().dailyKinds()
                || shares.getKindsList().contains(foodId)) {
            return growth;
        }
        return HumanGrowth.record(body, growth, loads, GrowthSource.GROWTH_SOURCE_TRAINING, VARIED_DIET, 1)
                .toBuilder().putDailyShares(VARIED_DIET,
                        shares.toBuilder().setCount(shares.getCount() + 1).addKinds(foodId).build()).build();
    }

    private static BodyGrowth nourish(BodySnapshot body, BodyGrowth growth, String foodId, long day,
                                      HumanGrowthRules rules) {
        // 不在表里的食物选不到对象，什么也不记；同一样当天只有前几份算数。
        var loads = HumanTraining.methodLoads(body, foodId, rules, RESTED);
        DailyShares shares = today(growth, foodId, day);
        if (loads.isEmpty() || shares.getCount() >= rules.meals().dailyServings()) {
            return growth;
        }
        return HumanGrowth.record(body, growth, loads, GrowthSource.GROWTH_SOURCE_FOOD, foodId, 1).toBuilder()
                .putDailyShares(foodId, shares.toBuilder().setCount(shares.getCount() + 1).build()).build();
    }

    private static DailyShares today(BodyGrowth growth, String id, long day) {
        // 跨了游戏日就从 0 重数。
        DailyShares shares = growth.getDailySharesOrDefault(id, DailyShares.getDefaultInstance());
        return shares.getDay() == day ? shares : DailyShares.newBuilder().setDay(day).build();
    }
}
