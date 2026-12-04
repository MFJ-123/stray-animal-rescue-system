package cn.edu.sar.autoconfig;

import cn.edu.sar.domain.animalcare.CareResponsibilityProvider;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * 注册 C4 的 CARE 责任提供方。
 *
 * <p>AccessService 要求每个模块只注册一个 ResponsibilityProvider。集成测试里可能已经
 * 用名为 careProvider 的测试夹具模拟 CARE，此时这里必须退让，避免同模块重复注册。</p>
 */
@AutoConfiguration
public class AnimalCareResponsibilityAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(name = "careProvider")
    public CareResponsibilityProvider careResponsibilityProvider(AnimalRepository animals) {
        return new CareResponsibilityProvider(animals);
    }
}
