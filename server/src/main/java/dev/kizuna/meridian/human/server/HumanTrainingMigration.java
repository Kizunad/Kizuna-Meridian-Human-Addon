package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.TissueTraining;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetTissueTraining;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.TissueTrainingAssignment;

import java.util.Objects;

/** 读档时让人体训练肌肉跟上当前训练配置；只产生替换意图，实际构型变更由 Framework 授权命令提交。 */
public final class HumanTrainingMigration {
    private HumanTrainingMigration() {
        // 不保存身体状态，迁移始终以当前实际模块为准。
    }

    /** 人体模板身体里训练定义与配置不一致（含缺失）的训练肌肉；全部一致或不是人体模板时返回空请求。 */
    public static SetTissueTraining outdated(BodySnapshot body, TissueTraining configured) {
        var request = SetTissueTraining.newBuilder();
        if (!body.template().id().value().equals(HumanContent.TEMPLATE_ID)) {
            return request.build();
        }
        Anatomy.TissueTraining expected = BodyProtobuf.fromTraining(configured);
        for (Anatomy.TissueDefinition tissue : body.structure().tissues()) {
            String id = tissue.id().value();
            if (HumanAnatomy.trainableMuscle(id) && !Objects.equals(tissue.training(), expected)) {
                var assignment = TissueTrainingAssignment.newBuilder()
                        .setTissueId(id)
                        .setTraining(configured)
                        .build();
                request.addTissues(assignment);
            }
        }
        return request.build();
    }
}
