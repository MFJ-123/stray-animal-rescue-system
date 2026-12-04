package cn.edu.sar.domain.b;

import cn.edu.sar.common.api.BusinessException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class CRescueDependencies {
    private final ObjectProvider<CRescuePort> ports;

    public CRescueDependencies(ObjectProvider<CRescuePort> ports) {
        this.ports = ports;
    }

    public CRescuePort require() {
        var port = ports.getIfAvailable();
        if (port == null) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "ANIMALCARE_UNAVAILABLE", "动物与附件服务尚未接入");
        }
        return port;
    }
}
