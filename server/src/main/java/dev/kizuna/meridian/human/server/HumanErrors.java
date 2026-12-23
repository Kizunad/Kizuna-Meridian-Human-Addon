package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;

/** 人体内容工具的错误集中定义；身体业务拒绝仍由框架协议表达。 */
public final class HumanErrors {
    public static final String CONTROL_DRIVER_MISSING = "玩家受控模式缺少唯一决策入口";
    public static final String INVALID_CONTROL_COMMAND = "玩家控制来源、载荷或会话无效";
    public static final String INVALID_CONTROL_PROTOCOL = "玩家控制协议无效";
    public static final String CONTROL_INTENT_TOO_LARGE = "受控意图超过边界";
    public static final String INVALID_CONTROL_INTENT_PROTOCOL = "受控意图协议无效";
    public static final String INVALID_CONTROL_INTENT = "受控意图身份或数值无效";
    public static final String CONTROL_TARGET_DENIED = "受控意图攻击目标越权";
    public static final String CONTROL_CHANNEL_MISSING = "缺少 Human 客户端控制通道";
    public static final String INVALID_REVIVAL = "人体复活寿元费用数据缺失或无效";
    public static final String INVALID_SLEEP_RULES = "人体睡觉恢复配置缺失或无效";
    public static final String INVALID_DAZE_RULES = "人体眩晕、岔气配置缺失或无效";
    public static final String INVALID_WHETSTONE_RULES = "磨石配置缺失或无效";
    public static final String INVALID_DRILL_RULES = "练身器械配置缺失或无效";
    public static final String REVIVAL_MESSAGE = "重伤复生，折损 %s 寿元";
    public static final String INVALID_TECHNIQUE_OPERATION = "功法宿主操作无效";
    public static final String TECHNIQUE_HOST_FAILED = "功法宿主请求处理失败";
    public static final String ENVIRONMENT_HOST_FAILED = "环境宿主请求处理失败";
    public static final String SAVE_FAILED = "人体世界存档写入失败，已保留待保存状态";
    public static final String ENVIRONMENT_CREDIT_FAILED = "环境待入账失败，已保留队列等待下次续窗";
    public static final String MIDDLE_JIAO_LOCKED = "请先右键使用《炁脉札记》和中焦残卷，再打开中焦周天，不必看完。";
    public static final String INVALID_CULTIVATION = "周天进度或人体模块配置无效";
    public static final String INVALID_PROGRESS = "身体内的修炼进度类型或版本无效";
    public static final String INVALID_GROWTH_RULES = "永久成长配置无效：上限、换算量、半衰期要是不小于 0 的数，硬度系数和保留比例在 0 到 1 之间";
    public static final String INVALID_GROWTH = "永久成长账或成长请求无效";
    public static final String INVALID_DAMAGE_KIND = "人体伤害需要已知的致伤机制";
    public static final String INVALID_SPILLOVER = "人体伤害蔓延配置或剂量无效";
    public static final String SPILLOVER_LOAD_FAILED = "人体伤害蔓延配置读取失败";
    public static final String SPILLOVER_ALREADY_INSTALLED = "伤害蔓延配置已安装，须在模组初始化时登记模板";
    public static final String SPILLOVER_UNKNOWN_SOURCE = "找不到随包伤害蔓延模板：";
    public static final String SPILLOVER_INVALID_TARGET = "伤害蔓延目标模板为空或重复：";
    public static final String INVALID_BREATHING =
            "人体吐纳配置无效：true_qi_gas_share、native_share 要是 0 到 1 之间的小数";
    public static final String BREATHING_LOAD_FAILED = "人体吐纳配置读取失败";
    public static final String INVALID_CULTIVATION_RULES = "中焦周天配置无效：true_qi_density_gain 要是大于 0 的小数，"
            + "true_qi_min_batch 要是大于 0、不超过 10 的小数";
    public static final String CULTIVATION_RULES_LOAD_FAILED = "中焦周天配置读取失败";
    public static final String INVALID_AGING_RULES = "自然年龄倍率配置无效";
    public static final String INVALID_TRAINING_RULES = "人体肌肉训练配置缺失或无效";
    public static final String AGING_LOAD_FAILED = "自然年龄倍率配置读取失败";
    public static final String DEBUG_PERMISSION = "真元调试需要管理员权限等级 2";
    public static final String DIFFUSION_ENTRY_MISSING = "当前身体不存在指定经脉或有效摄入出口";
    public static final String INVALID_REFINE_RECIPE = "炼化配方族必须按器官种类与相态唯一，且只有一项无属性投料和一项本行产物";
    public static final String INVALID_REFINE_PROGRESS = "五脏炼化进度类型或版本无效";
    public static final String REFINE_ORGAN_UNAVAILABLE = "对应脏器已受伤，炼化中止";
    public static final String REFINE_PATH_MISSING = "对应脏器与所属经脉未连通，无法炼化";
    public static final String REFINE_RECIPE_MISSING = "当前境界炼不了这一脏";
    public static final String REFINE_QI_MISSING = "%s里没有可炼的%s真元";
    public static final String REFINE_BODY_MISSING = "炼化的施放者没有人体";
    public static final String REFINE_END_REJECTED = "炼化收尾被身体拒绝，任务按起批窗口自行收尾";
    public static final String TRAINING_REJECTED = "练法成长被身体拒绝，这一次不记";

    public static String debugRejected(FailureCode code) {
        // 调试不能跳过容量预约和身体状态，保留失败码方便定位。
        String reason = switch (code) {
            case CAPACITY_EXCEEDED -> "注入超过当前可用容量（已扣除在途预约），请减小剂量";
            case MODULE_NOT_FOUND -> DIFFUSION_ENTRY_MISSING;
            case MODULE_UNAVAILABLE -> "目标经脉受损，无法注入";
            case BODY_DEAD -> "身体已经死亡";
            case ACCESS_DENIED -> DEBUG_PERMISSION;
            default -> "真元调试未提交";
        };
        return reason + "（" + code + "）";
    }
    public static final String TEMPLATE_REQUIRED = "需要已注册的人体模板";
    public static final String INVALID_OPENING_POLICY = "人体开脉条件配置不完整或超出可计算范围";
    public static final String INVALID_INHERITANCE = "受功凭据与当前身体或原案不符";
    public static final String TEMPLATE_MISMATCH = "出生候选必须使用 human:adult 的第一版模板";
    public static final String EXPORT_DIRECTORY_REQUIRED = "需要唯一的内容导出目录参数";
    public static final String EXPORT_FAILED = "人体 Protobuf 内容导出失败";
    public static final String INVALID_SAVED_BODY = "人体存档损坏或版本不兼容，已停止加载，未重置身体";
    public static final String INVALID_MOVEMENT_TIME = "人体运动结算时间不能倒退或跨过未记录的运动切换";
    public static final String INVALID_STAMINA = "运动肌耐力或分摊费用超出可计算范围";
    public static final String INVALID_FLIGHT_TIME = "飞行时间必须是有限非负 tick";
    public static final String BODY_MISSING = "你还没有可用的身体";
    public static final String TISSUE_MISSING = "当前人体不存在此组织";
    public static final String STATUS_VIEW_REQUIRED = "身体状态视图不能为空";
    public static final String STATUS_DETAIL_DUPLICATE = "/meridian body status full 已由其他附属登记";
    public static final String HOST_FAILED = "身体状态更新失败，已暂停当前身体";
    public static final String STOP_CLEANUP_FAILED = "停服时清理玩家人体失败";
    public static final String HOST_REJECTED = "人体宿主拒绝请求";
    public static final String HOST_RECOVERY = HOST_FAILED + "。请退出世界并重进以恢复，身体数据不会丢失。"
            + "若仍失败，请保留日志联系服主。";
    public static final String INVALID_GATHERING_RESPONSE = "吐纳核心返回了无法解码的响应";
    public static final String UI_CHANNEL_MISSING = "客户端缺少必需的 Meridian UI 接收通道";

    public static IllegalStateException invalidGatheringResponse(Exception cause) {
        // 保留真正的协议损坏原因，不把它伪装为玩家能力不足。
        return new IllegalStateException(INVALID_GATHERING_RESPONSE, cause);
    }

    public static HostRejected hostRejected(FailureCode code) {
        // 保留协议失败码供宿主中止当前事件，避免失败后继续切换动作。
        return new HostRejected(code);
    }

    public static final class HostRejected extends IllegalStateException {
        private final FailureCode code;

        private HostRejected(FailureCode code) {
            // 协议拒绝保存为结构化值，不从运行时文案反解析失败码。
            super(hostRejectedMessage(code));
            this.code = code;
        }

        public FailureCode code() {
            // 返回原始框架失败码，让宿主直接编码业务拒绝。
            return code;
        }
    }

    private static String hostRejectedMessage(FailureCode code) {
        // 拒绝本身不暂停身体，文案只说原因和失败码；真正暂停身体时由宿主另记 HOST_FAILED。
        String reason = switch (code) {
            case INSUFFICIENT_QI -> "真元余额不足";
            case NUMERIC_LIMIT -> "真元数量超出可精确结算的范围";
            case INVALID_REQUEST -> "请求无效";
            case REQUEST_ID_CONFLICT -> "请求号与已受理的内容冲突";
            case ENVIRONMENT_UNAVAILABLE -> "区域环境暂不可用";
            default -> "请求未执行";
        };
        return HOST_REJECTED + "：" + reason + "（" + code + "）";
    }

    public static String openingRejected(FailureCode code) {
        // 玩家提示只解释可调整的条件，不带内部失败码。
        String reason = switch (code) {
            case INSUFFICIENT_QI -> "全身内腔储量不足 80%，请继续吐纳";
            case OPENING_BUSY -> "已有正在进行的开脉任务，请先暂停当前开脉";
            case MERIDIAN_ALREADY_OPENED -> "这条经脉已经开脉完成";
            case OPENING_NOT_ACTIVE -> "当前没有正在运行的开脉任务";
            case OPENING_RULE_NOT_FOUND -> "没有对应经脉的开脉规则";
            case OPENING_REQUIREMENTS_UNMET -> "经脉承受度、脑耐力或精力未达到开脉要求";
            case MODULE_NOT_FOUND, MODULE_UNAVAILABLE, ROUTE_UNAVAILABLE -> "所需部位、器官或经脉不可用";
            default -> "开脉请求未执行";
        };
        return reason;
    }

    public static IllegalStateException invalidSave(Exception cause) {
        // 加载失败必须保留原文件，不能用出生模板覆盖已有玩家。
        return new IllegalStateException(INVALID_SAVED_BODY, cause);
    }

    private HumanErrors() {
        // 内容工具使用同一组可追踪文案，避免把运行时错误分散在定义构造中。
    }

    public static IllegalArgumentException invalid(String message) {
        // 只描述内容接入错误，不替换框架已有的固定失败码。
        return new IllegalArgumentException(message);
    }

    public static IllegalStateException exportFailed(Exception cause) {
        // 保留文件系统原因供构建日志诊断，不吞掉不完整导出。
        return new IllegalStateException(EXPORT_FAILED, cause);
    }

    public static IllegalStateException demoRejected(FailureCode code) {
        // 演示请求失败时令构建返回非零状态，避免把半条聚气链误报成运行成功。
        return new IllegalStateException("聚气演示请求失败：" + code);
    }
}
