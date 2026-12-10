package com.claimiq;

import static com.claimiq.Support.*;
import static org.springframework.http.HttpStatus.*;
import java.util.*;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class Operations {
    private final JdbcTemplate db;
    private final ClaimsController claims;
    Operations(JdbcTemplate db,ClaimsController claims) { this.db=db; this.claims=claims; }

    @GetMapping("/notifications") List<Map<String,Object>> notifications(@AuthenticationPrincipal Jwt jwt) {
        return db.queryForList("select * from notifications where user_id=? order by created_at desc limit 100",actor(jwt));
    }
    @PatchMapping("/notifications/{id}/read") void read(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        require(db.update("update notifications set is_read=true where id=? and user_id=?",id,actor(jwt))==1,NOT_FOUND,"Notification not found");
    }
    @PostMapping("/notifications/read-all") void readAll(@AuthenticationPrincipal Jwt jwt) {
        db.update("update notifications set is_read=true where user_id=?",actor(jwt));
    }

    @GetMapping("/admin/users") List<Map<String,Object>> users(@RequestParam(defaultValue="0") int page) {
        require(page>=0 && page<=10000,BAD_REQUEST,"Invalid page");
        return db.queryForList("select id,name,email,role from users order by email limit 50 offset ?",page*50);
    }
    @PatchMapping("/admin/users/{id}/roles") @Transactional void roleChange(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID id,@RequestBody Map<String,String> body) {
        String role=body.getOrDefault("role","");
        require(Set.of("CUSTOMER","CLAIMS_OFFICER","FRAUD_ANALYST","ADMIN").contains(role),BAD_REQUEST,"Invalid role");
        require(!actor(jwt).equals(id),BAD_REQUEST,"You cannot change your own role");
        require(db.update("update users set role=? where id=?",role,id)==1,NOT_FOUND,"User not found");
        db.update("delete from refresh_tokens where user_id=?",id);
        audit(db,jwt,"ROLE_CHANGED",id,role);
    }
    @GetMapping("/admin/audit-logs") List<Map<String,Object>> auditLogs(@RequestParam(required=false) String action) {
        if(action==null) return db.queryForList("select * from audit_logs order by id desc limit 100");
        return db.queryForList("select * from audit_logs where action=? order by id desc limit 100",action);
    }
    @GetMapping("/admin/settings") List<Map<String,Object>> settings() { return db.queryForList("select * from settings order by name"); }
    @PatchMapping("/admin/settings/{name}") @Transactional void setting(@AuthenticationPrincipal Jwt jwt,
            @PathVariable String name,@RequestBody Map<String,Integer> body) {
        int value=body.getOrDefault("value",0);
        int max=name.equals("high_risk")?100:365;
        require(Set.of("high_risk","submission_days").contains(name) && value>=1 && value<=max,BAD_REQUEST,"Invalid threshold");
        db.update("update settings set setting_value=? where name=?",value,name);
        audit(db,jwt,"SETTING_CHANGED",actor(jwt),name+" = "+value);
    }

    @GetMapping("/fraud/alerts") List<Map<String,Object>> alerts(@RequestParam(defaultValue="0") int minimumRisk) {
        return db.queryForList("select a.*,c.risk_score,c.amount,c.created_at from fraud_alerts a join claims c on c.id=a.claim_id where c.risk_score>=? order by c.risk_score desc",minimumRisk);
    }
    @GetMapping("/claims/{id}/assessment") Map<String,Object> claimAssessment(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"ADMIN","CLAIMS_OFFICER","FRAUD_ANALYST");
        claims.access(jwt,id,false);
        var rows=db.queryForList("select payload from fraud_assessments where claim_id=?",id);
        if(rows.isEmpty()) {
            var jobs=db.queryForList("select state from processing_jobs where claim_id=?",id);
            return Map.of("state",jobs.isEmpty()?"PENDING":jobs.getFirst().get("state"));
        }
        return rows.getFirst();
    }
    @GetMapping("/fraud/assessments/{id}") Map<String,Object> fraudAssessment(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return claimAssessment(jwt,id);
    }
    @GetMapping("/fraud/alerts/{id}/notes") List<Map<String,Object>> notes(@PathVariable UUID id) {
        return db.queryForList("select * from investigation_notes where alert_id=? order by created_at",id);
    }
    @PostMapping({"/fraud/alerts/{id}/investigate","/fraud/alerts/{id}/resolve"}) @Transactional
    void investigate(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@Valid @RequestBody ClaimsController.Reason request,
                     jakarta.servlet.http.HttpServletRequest http) {
        var lookup=one(db,"select claim_id from fraud_alerts where id=?",id);
        UUID claimId=(UUID)lookup.get("claim_id");
        var claim=claims.access(jwt,claimId,true);
        var alert=one(db,"select * from fraud_alerts where id=? for update",id);
        require(!alert.get("status").equals("RESOLVED"),CONFLICT,"Alert is already resolved");
        boolean resolve=http.getServletPath().endsWith("/resolve");
        db.update("insert into investigation_notes(alert_id,actor_id,note) values (?,?,?)",id,actor(jwt),request.reason());
        db.update("update fraud_alerts set status=? where id=?",resolve?"RESOLVED":"INVESTIGATING",id);
        if(resolve) {
            ClaimsController.checkState(claim,"FRAUD_REVIEW");
            claims.transition(claimId,jwt,claim,"UNDER_REVIEW","Fraud investigation closed. Officer review required.");
        }
        audit(db,jwt,resolve?"FRAUD_RESOLVED":"FRAUD_INVESTIGATED",claimId,id.toString());
    }

    private record Scope(String where,List<Object> args) {}
    private Scope scope(Jwt jwt,String category,String status,String from,String to,Integer minRisk) {
        allow(jwt,"ADMIN","CLAIMS_OFFICER","FRAUD_ANALYST");
        var sql=new StringBuilder(" where c.status<>'DRAFT'");
        var args=new ArrayList<>();
        if(role(jwt).equals("CLAIMS_OFFICER")) { sql.append(" and c.officer_id=?"); args.add(actor(jwt)); }
        if(role(jwt).equals("FRAUD_ANALYST")) sql.append(" and exists(select 1 from fraud_alerts a where a.claim_id=c.id)");
        if(category!=null) { sql.append(" and b.category=?"); args.add(category); }
        if(status!=null) { sql.append(" and c.status=?"); args.add(status); }
        if(from!=null) { sql.append(" and c.created_at>=?"); args.add(java.time.LocalDate.parse(from).atStartOfDay().atOffset(java.time.ZoneOffset.UTC)); }
        if(to!=null) { sql.append(" and c.created_at<?"); args.add(java.time.LocalDate.parse(to).plusDays(1).atStartOfDay().atOffset(java.time.ZoneOffset.UTC)); }
        if(minRisk!=null) { sql.append(" and c.risk_score>=?"); args.add(minRisk); }
        return new Scope(sql.toString(),args);
    }
    private static final String FROM=" from claims c join insurance_policies p on p.id=c.policy_id join insurance_products b on b.id=p.product_id";

    @GetMapping("/analytics/overview") Map<String,Object> overview(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required=false) String category,@RequestParam(required=false) String status,
            @RequestParam(required=false) String from,@RequestParam(required=false) String to,@RequestParam(required=false) Integer minRisk) {
        var scope=scope(jwt,category,status,from,to,minRisk);
        Object[] args=scope.args().toArray();
        var totals=one(db,"""
            select count(*) total_claims, coalesce(sum(c.amount),0) total_claimed,
            coalesce(sum(c.approved),0) total_approved,
            count(case when c.status='REJECTED' then 1 end) rejected,
            count(case when c.status in ('APPROVED','PARTIALLY_APPROVED','SETTLED') then 1 end) approved,
            count(case when c.status in ('SUBMITTED','UNDER_REVIEW','ADDITIONAL_INFORMATION_REQUIRED','FRAUD_REVIEW','DOCUMENT_VERIFICATION') then 1 end) pending,
            count(case when c.risk_score>=(select setting_value from settings where name='high_risk') then 1 end) high_risk,
            coalesce(avg((extract(epoch from c.decided_at)-extract(epoch from c.submitted_at))/3600),0) avg_processing_hours
            """+FROM+scope.where(),args);
        var policyCounts=role(jwt).equals("ADMIN")
            ? one(db,"""
                select count(*) total_policies,
                count(case when p.status='ACTIVE' and p.expires_on>=current_date then 1 end) active_policies
                from insurance_policies p join insurance_products b on b.id=p.product_id
                where (? = '' or b.category=?) 
                """,category==null?"":category,category==null?"":category)
            : one(db,"select count(distinct p.id) total_policies, count(distinct case when p.status='ACTIVE' and p.expires_on>=current_date then p.id end) active_policies"+FROM+scope.where(),args);
        totals.putAll(policyCounts);
        long approved=((Number)totals.get("approved")).longValue();
        long rejected=((Number)totals.get("rejected")).longValue();
        totals.put("approval_rate",approved+rejected==0?0:Math.round(1000.0*approved/(approved+rejected))/10.0);
        return Map.of("totals",totals,
            "statuses",db.queryForList("select c.status label,count(*) count"+FROM+scope.where()+" group by c.status order by c.status",args),
            "categories",db.queryForList("select b.category label,count(*) count"+FROM+scope.where()+" group by b.category order by b.category",args),
            "risk",db.queryForList("select case when c.risk_score is null then 'Pending' when c.risk_score >= (select setting_value from settings where name='high_risk') then 'High' when c.risk_score>=30 then 'Medium' else 'Low' end label,count(*) count"+FROM+scope.where()+" group by 1 order by 1",args),
            "processing",db.queryForList("select b.category label, avg((extract(epoch from c.decided_at)-extract(epoch from c.submitted_at))/3600) count"+FROM+scope.where()+" and c.decided_at is not null group by b.category order by b.category",args),
            "workload",db.queryForList("select coalesce(u.name,'Unassigned') label,count(*) count"+FROM+" left join users u on u.id=c.officer_id"+scope.where()+" and c.status in ('SUBMITTED','DOCUMENT_VERIFICATION','UNDER_REVIEW','FRAUD_REVIEW','ADDITIONAL_INFORMATION_REQUIRED') group by 1 order by 2 desc",args),
            "trend",db.queryForList("select extract(year from c.created_at) yr, extract(month from c.created_at) mo, count(*) count, sum(c.amount) amount, coalesce(sum(c.approved),0) approved"+FROM+scope.where()+" group by 1,2 order by 1,2",args));
    }

    @GetMapping({"/analytics/claims-trend","/analytics/risk-distribution","/analytics/processing-time"})
    Object chart(@AuthenticationPrincipal Jwt jwt,@RequestParam(required=false) String category,
            @RequestParam(required=false) String status,@RequestParam(required=false) String from,
            @RequestParam(required=false) String to,@RequestParam(required=false) Integer minRisk,
            jakarta.servlet.http.HttpServletRequest request) {
        String key=switch(request.getServletPath()) {
            case "/api/v1/analytics/claims-trend" -> "trend";
            case "/api/v1/analytics/risk-distribution" -> "risk";
            default -> "processing";
        };
        return overview(jwt,category,status,from,to,minRisk).get(key);
    }

    @GetMapping(value="/analytics/export",produces="text/csv") ResponseEntity<String> export(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required=false) String category,@RequestParam(required=false) String status,
            @RequestParam(required=false) String from,@RequestParam(required=false) String to,@RequestParam(required=false) Integer minRisk) {
        var scope=scope(jwt,category,status,from,to,minRisk);
        var rows=db.queryForList("select c.id,b.category,c.status,c.amount,c.approved,c.risk_score"+FROM+scope.where()+" order by c.created_at desc",scope.args().toArray());
        var csv=new StringBuilder("id,category,status,amount,approved,risk_score\n");
        for(var row:rows) {
            csv.append(String.join(",",List.of("id","category","status","amount","approved","risk_score").stream()
                .map(key->Objects.toString(row.get(key),"")).toList())).append('\n');
        }
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=claimiq-claims.csv").body(csv.toString());
    }
}
