package cn.edu.sar.domain.adoption.adapter;

import cn.edu.sar.domain.adoption.FollowUpPort;
import cn.edu.sar.domain.followup.CreditService;
import cn.edu.sar.domain.followup.VisitService;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * 领养模块对 C6 的真实适配器：资格校验直接委托 CreditService，
 * 交接后三次回访委托 VisitService.createVisits（REQUIRED，加入本模块外层事务）。
 */
@Component
public class FollowUpAdapter implements FollowUpPort {

    private final CreditService credits;
    private final VisitService visits;

    public FollowUpAdapter(CreditService credits, VisitService visits) {
        this.credits = credits;
        this.visits = visits;
    }

    @Override
    public void requireEligible(long applicantId) {
        credits.requireEligible(applicantId);
    }

    @Override
    public void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt, Long reviewerId) {
        // 序号 1/2/3 由 E 负责，D 提供交接时刻与交接前的临时照护人；E 会剔除无效志愿者后落库。
        visits.createVisits(adoptionId, handoverAt, reviewerId);
    }
}
