package cn.edu.sar;

import cn.edu.sar.autoconfig.AnimalCareResponsibilityAutoConfiguration;
import cn.edu.sar.domain.access.ResponsibilityProvider;
import cn.edu.sar.domain.animalcare.CareResponsibilityProvider;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AnimalCareResponsibilityAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AnimalCareResponsibilityAutoConfiguration.class))
        .withBean(AnimalRepository.class, () -> mock(AnimalRepository.class));

    @Test
    void registersCareProviderWhenNoFixtureProvidesIt() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(CareResponsibilityProvider.class);
            assertThat(context.getBean(CareResponsibilityProvider.class).module()).isEqualTo("CARE");
        });
    }

    @Test
    void backsOffWhenAccessFixtureAlreadyProvidesCare() {
        runner.withUserConfiguration(AccessIT.Fixtures.class).run(context -> {
            assertThat(context).doesNotHaveBean(CareResponsibilityProvider.class);
            // 替身里只剩 CARE；FOLLOWUP 由 domain/followup/FollowUpResponsibility 提供真实实现，
            // 同模块注册两个提供者会让 AccessService 拒绝启动，所以这里只核对 CARE 这一个。
            assertThat(context.getBeansOfType(ResponsibilityProvider.class).values())
                .filteredOn(provider -> "CARE".equals(provider.module()))
                .containsExactly(context.getBean("careProvider", ResponsibilityProvider.class));
        });
    }
}
