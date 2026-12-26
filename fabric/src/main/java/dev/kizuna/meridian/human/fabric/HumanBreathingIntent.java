package dev.kizuna.meridian.human.fabric;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.human.protocol.pb.HumanBreathingMessages.BreathingIntent;
import dev.kizuna.meridian.human.server.HumanErrors;

/** 睡觉打断的自动吐纳记在身体进度里的那一份：躺下时写，起床接上后清。 */
final class HumanBreathingIntent {
    static final String KEY = "meridian_human:breathing_intent";
    /** 与 Framework 自动吐纳等耐力时的状态文字一致。 */
    static final String WAITING_STAMINA = "呼吸耐力不足，恢复后自动继续";
    private static final int SCHEMA = 1;

    private HumanBreathingIntent() {
        // 只负责读写格式，什么时候接由身体判断。
    }

    static boolean saved(BodySnapshot body) {
        // 旧存档没有这一项，等于没有要接的。
        Any payload = body.addonProgress().get(KEY);
        if (payload == null) {
            return false;
        }
        try {
            BreathingIntent intent = payload.unpack(BreathingIntent.class);
            if (intent.getSchemaVersion() != SCHEMA) {
                throw HumanErrors.invalid(HumanErrors.INVALID_PROGRESS);
            }
            return intent.getResumeAutomatic();
        } catch (InvalidProtocolBufferException invalid) {
            throw HumanErrors.invalid(HumanErrors.INVALID_PROGRESS);
        }
    }

    static Any pack(boolean resume) {
        return Any.pack(BreathingIntent.newBuilder().setSchemaVersion(SCHEMA).setResumeAutomatic(resume).build());
    }
}
