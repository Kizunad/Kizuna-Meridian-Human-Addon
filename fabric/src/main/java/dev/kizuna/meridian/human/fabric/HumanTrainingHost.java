package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanErrors;
import dev.kizuna.meridian.human.server.HumanGrowthRules;
import dev.kizuna.meridian.human.server.HumanTraining;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.server.TechniqueCastEndReason;
import dev.kizuna.meridian.technique.server.TechniqueCastEnded;
import dev.kizuna.meridian.technique.server.TechniqueService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 练法：玩家完整练完一次练法表里的功法（走到收势、没被打断或拒绝），按表给成长账记待巩固负荷。
 * 功法结束事件不带功法 ID，所以起手检查时先按施放 ID 记下功法，结束时再取。
 */
final class HumanTrainingHost {
    private static final Logger LOG = LoggerFactory.getLogger(HumanTrainingHost.class);
    /** 玩家 → 正在施放的练法（施放 ID 与功法 ID）；只记练法表里的功法。 */
    private static final Map<UUID, Cast> CASTS = new ConcurrentHashMap<>();

    private record Cast(String castId, String techniqueId, HumanTraining.Readiness before) { }

    private HumanTrainingHost() {
        // 只有静态入口。
    }

    static void initialize() {
        // 服务每次启动重新挂起手检查；结束事件全局只挂一次。
        TechniqueFabric.SERVICE_STARTED.register(HumanTrainingHost::start);
        TechniqueFabric.CAST_ENDED.register(HumanTrainingHost::end);
    }

    private static void start(TechniqueService service) {
        CASTS.clear();
        service.addCastCheck(HumanTrainingHost::remember);
    }

    private static Optional<String> remember(UUID entityUuid, CastRequest request) {
        // 只做记录，从不拒绝起手；不是练法的功法不记，也顺手清掉这名玩家上一条没结束的记录。
        String techniqueId = request.getTechnique().getId();
        if (HumanGrowthRules.configured().method(techniqueId).isEmpty()) {
            CASTS.remove(entityUuid);
        } else {
            // 起式时量一下有多累，收势时按这个打折；身体还没就绪就当作不累（收势时也记不上）。
            HumanPlayerBody body = HumanTechniqueHost.effectBody(entityUuid);
            var before = body == null ? new HumanTraining.Readiness(Map.of(), Map.of()) : body.methodReadiness();
            CASTS.put(entityUuid, new Cast(request.getCastId(), techniqueId, before));
        }
        return Optional.empty();
    }

    private static void end(TechniqueCastEnded event) {
        // 只有正常收势且没有失败的那次才算练完一次；被打、被拒、掉线都不记。
        Cast cast = CASTS.get(event.entityUuid());
        if (cast == null || !cast.castId().equals(event.castId())) {
            return;
        }
        CASTS.remove(event.entityUuid());
        if (event.reason() != TechniqueCastEndReason.COMPLETED
                || event.outcome().getFailure() != TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED) {
            return;
        }
        HumanPlayerBody body = HumanTechniqueHost.effectBody(event.entityUuid());
        if (body == null) {
            return;
        }
        try {
            if (body.recordMethod(HumanTechniqueHost.nowMillis(), cast.techniqueId(), cast.before())) {
                HumanTechniqueHost.bodyChanged(event.entityUuid());
            }
        } catch (HumanErrors.HostRejected rejected) {
            LOG.warn(HumanErrors.TRAINING_REJECTED, rejected);
        }
    }
}
