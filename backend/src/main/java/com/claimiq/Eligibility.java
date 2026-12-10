package com.claimiq;

import static com.claimiq.Support.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class Eligibility {
    private final JdbcTemplate db;

    Eligibility(JdbcTemplate db) { this.db=db; }

    record Finding(String id,boolean passed,String severity,String explanation) {}

    static BigDecimal afterDeductible(BigDecimal amount, BigDecimal deductible) {
        return amount.subtract(deductible).max(BigDecimal.ZERO);
    }

    static boolean active(String status, LocalDate end, LocalDate today) {
        return "ACTIVE".equals(status) && !today.isAfter(end);
    }

    static boolean withinPolicy(LocalDate start, LocalDate end, LocalDate incident) {
        return !incident.isBefore(start) && !incident.isAfter(end);
    }

    static boolean waitingPeriodMet(LocalDate start, LocalDate incident, int days) {
        return !incident.isBefore(start.plusDays(days));
    }

    void evaluate(UUID id, Map<String,Object> claim) {
        var policy=one(db,"""
            select p.status,p.starts_on,p.expires_on,p.remaining,b.required_document,b.waiting_days,b.deductible,b.exclusion
            from insurance_policies p join insurance_products b on b.id=p.product_id where p.id=?
            """,claim.get("policy_id"));
        LocalDate start=LocalDate.parse(policy.get("starts_on").toString());
        LocalDate end=LocalDate.parse(policy.get("expires_on").toString());
        LocalDate incident=LocalDate.parse(claim.get("incident_on").toString());
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        int deadline=db.queryForObject("select setting_value from settings where name='submission_days'",Integer.class);
        boolean documents=db.queryForObject("select count(*) from claim_documents where claim_id=? and kind=?",Integer.class,id,policy.get("required_document"))>0;
        boolean duplicate=db.queryForObject("""
            select count(*) from claims where policy_id=? and incident_on=? and amount=? and id<>? and status<>'DRAFT'
            """,Integer.class,claim.get("policy_id"),claim.get("incident_on"),claim.get("amount"),id)>0;
        boolean possibleExclusion=claim.get("description").toString().toLowerCase(Locale.ROOT)
            .contains(policy.get("exclusion").toString().toLowerCase(Locale.ROOT));
        var findings=List.of(
            new Finding("POLICY_ACTIVE",active((String)policy.get("status"),end,today),"REVIEW","Current policy must be active."),
            new Finding("INCIDENT_WINDOW",withinPolicy(start,end,incident),"REVIEW","Incident must fall within "+start+" and "+end+"."),
            new Finding("SUBMISSION_WINDOW",ChronoUnit.DAYS.between(incident,today)<=deadline,"REVIEW","File within "+deadline+" days of the incident."),
            new Finding("WAITING_PERIOD",waitingPeriodMet(start,incident,((Number)policy.get("waiting_days")).intValue()),"REVIEW","Waiting period is "+policy.get("waiting_days")+" days."),
            new Finding("AVAILABLE_COVERAGE",((BigDecimal)claim.get("amount")).compareTo((BigDecimal)policy.get("remaining"))<=0,"REVIEW","Remaining coverage is INR "+policy.get("remaining")+"."),
            new Finding("REQUIRED_DOCUMENT",documents,"REVIEW","Required evidence: "+policy.get("required_document")+"."),
            new Finding("DUPLICATE_CLAIM",!duplicate,"REVIEW","Compares policy, incident date and claim amount."),
            new Finding("DEDUCTIBLE",true,"INFO","Deductible is INR "+policy.get("deductible")+"."),
            new Finding("POSSIBLE_EXCLUSION",!possibleExclusion,"REVIEW","Officer should verify exclusion: "+policy.get("exclusion")+"."));
        db.update("delete from claim_rule_results where claim_id=?",id);
        for (Finding finding:findings)
            db.update("insert into claim_rule_results values (?,?,?,?,?)",id,finding.id(),finding.passed(),finding.severity(),finding.explanation());
    }
}
