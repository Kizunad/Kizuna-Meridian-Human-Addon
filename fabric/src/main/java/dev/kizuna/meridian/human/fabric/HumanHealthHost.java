package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.server.BodyHealthHost;

import java.util.Optional;

/** Fabric 的 meridian_health_host 服务；实例由加载器发现，世界绑定由主入口安装。 */
public final class HumanHealthHost implements BodyHealthHost {
    private static BodyHealthHost delegate;

    static void bind(BodyHealthHost host) {
        // 服务对象不持有第二套身体；每次调用都进入当前世界的宿主。
        delegate = host;
    }

    @Override
    public Optional<BodyMessages.BodySnapshot> committed(String subjectId) {
        // 已提交的玩家身体，按版本缓存的同一份消息；不结清、不建身。模组加载阶段没有世界时不认领。
        if (delegate == null) {
            return Optional.empty();
        }
        return delegate.committed(subjectId);
    }

    @Override
    public Optional<BodyMessages.BodySnapshot> inspect(String subjectId) {
        // 结清到当前世界时钟的玩家身体；不过字节。
        if (delegate == null) {
            return Optional.empty();
        }
        return delegate.inspect(subjectId);
    }

    @Override
    public byte[] exchange(byte[] payload) {
        // 模组加载阶段尚无世界时明确未绑定，不提前创建玩家或默认人体。
        if (delegate == null) {
            var request = HealthHostProtobuf.decodeRequest(payload);
            return HealthHostProtobuf.encodeResponse(HealthHostResponse.newBuilder().setProtocolVersion(1)
                    .setRequestId(request.getRequestId()).setUnbound(true).build());
        }
        return delegate.exchange(payload);
    }

    @Override
    public HealthHostResponse handle(HealthHostRequest request) {
        // 对象入口同样转给当前世界的宿主；没有世界时照样回未绑定。
        if (delegate == null) {
            HealthHostProtobuf.checkRequest(request);
            return HealthHostResponse.newBuilder().setProtocolVersion(1)
                    .setRequestId(request.getRequestId()).setUnbound(true).build();
        }
        return delegate.handle(request);
    }
}
