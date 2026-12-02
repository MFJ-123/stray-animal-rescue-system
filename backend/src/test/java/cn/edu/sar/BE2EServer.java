package cn.edu.sar;

import cn.edu.sar.domain.b.CRescuePort;
import java.util.List;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import static cn.edu.sar.domain.b.BCommands.*;

public final class BE2EServer {
    private BE2EServer() {}

    public static void main(String[] args) {
        String url = System.getenv("SAR_DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/sar_b_[a-zA-Z0-9_]+(?:[?].*)?")) {
            throw new IllegalArgumentException("Browser fixtures require an isolated sar_b_ MySQL schema on loopback");
        }
        new SpringApplicationBuilder(SarApplication.class, Fixtures.class)
            .run("--spring.flyway.locations=classpath:db/migration,classpath:db/b-migration-fixtures",
                "--server.address=127.0.0.1", "--sar.outbox.enabled=false", "--sar.rescue.reminder.enabled=false");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean ApplicationRunner isolatedAnimalType(JdbcTemplate db) {
            return args -> db.update("INSERT IGNORE INTO animal_type(id,code,name) VALUES(1,'B_E2E_UNKNOWN','浏览器测试动物')");
        }

        @Bean CRescuePort browserCarePort(JdbcTemplate db) {
            return new CRescuePort() {
                @Override public void requireAnimalType(long actor, long type) {
                    if (db.queryForList("SELECT id FROM animal_type WHERE id=? AND active FOR SHARE", Long.class, type).isEmpty()) {
                        throw invalid("无效的测试动物类别");
                    }
                }

                @Override public void bindAttachments(long actor, String scope, long object, List<Long> attachments) {
                    if (!attachments.equals(List.of(71L)) || !scope.equals("CLUE_REVIEW")) throw forbidden();
                }

                @Override public Download authorizeDownload(long actor, String scope, long object, long attachment) {
                    throw missing();
                }

                @Override public void checkAnimal(long actor, long animal) {
                    if (db.queryForList("SELECT id FROM animal WHERE id=? FOR UPDATE", Long.class, animal).isEmpty()) throw missing();
                }

                @Override public void checkPendingCareTransfer(long actor, long animal) {
                    // Local fixtures do not represent D/C's formal animal-care transfers.
                }
            };
        }
    }
}
