package cn.edu.sar;

import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.b.CRescueDependencies;
import cn.edu.sar.domain.b.CRescuePort;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import cn.edu.sar.domain.access.SessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"sar.outbox.enabled=false", "sar.rescue.reminder.enabled=false"})
@AutoConfigureMockMvc
class BMissingCareIT {
    @TestBean(enforceOverride = true) CRescueDependencies isolatedCare;
    static CRescueDependencies isolatedCare() {
        return new CRescueDependencies(new StaticListableBeanFactory().getBeanProvider(CRescuePort.class));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccessService access;
    @Autowired SessionService sessions;
    @Autowired JdbcTemplate jdbc;

    @Test void absentCareServiceReturns503AndLeavesNoReceipt() throws Exception {
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        assertThat(schema.startsWith("sar_b_")
            || ("true".equals(System.getenv("CI")) && "sar_foundation_ci".equals(schema))).isTrue();
        String key = UUID.randomUUID().toString();
        String password = "BOnlyFixture123";
        var user = access.register("b" + key.substring(0, 8), password, "项目测试");
        String token = sessions.login(user.account(), password, key).token();
        var csrf = mvc.perform(get("/api/v1/csrf")).andExpect(status().isOk()).andReturn()
            .getResponse().getCookie("XSRF-TOKEN");
        assertThat(csrf).isNotNull();
        var body = Map.of("typeId", "1", "region", "测试区域", "detailLocation", "测试内部位置",
            "foundAt", Instant.now().minusSeconds(60).toString(), "description", "这些受伤动物在该区域短暂停留，现场已经完成基本检查。",
            "attachmentIds", List.of("1"), "requestKey", key);
        mvc.perform(post("/api/v1/clues").cookie(new Cookie("SAR_SESSION", token), csrf)
            .header("X-XSRF-TOKEN", csrf.getValue()).contentType("application/json").content(json.writeValueAsString(body)))
            .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("ANIMALCARE_UNAVAILABLE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM idempotency_receipt WHERE request_key=?", Long.class, key)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM clue WHERE reporter_id=?", Long.class, Long.parseLong(user.id()))).isZero();
    }
}
