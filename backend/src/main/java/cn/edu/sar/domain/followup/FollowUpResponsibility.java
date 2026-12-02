package cn.edu.sar.domain.followup;

import cn.edu.sar.domain.access.AccessModels.Responsibility;
import cn.edu.sar.domain.access.ResponsibilityProvider;
import cn.edu.sar.domain.followup.FollowUpModels.Visit;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** 向资格暂停检查报告未结回访：应访未提交、待补充或待核验都算在办。 */
@Component
public class FollowUpResponsibility implements ResponsibilityProvider {
    private final FollowUpRepository repo;
    public FollowUpResponsibility(FollowUpRepository repo) { this.repo = repo; }
    public String module() { return "FOLLOWUP"; }
    public List<Responsibility> findOpen(long userId) {
        var open = new ArrayList<Responsibility>();
        for (Visit visit : repo.openVisitsOfReviewer(userId))
            open.add(new Responsibility("VISIT", Long.toString(visit.id()),
                "第" + visit.sequenceNo() + "次回访待完成（" + visit.state() + "）", "/followup/visits/" + visit.id()));
        return open;
    }
}
