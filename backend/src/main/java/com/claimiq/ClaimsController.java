package com.claimiq;

import static com.claimiq.Support.*;
import static org.springframework.http.HttpStatus.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class ClaimsController {
    private final JdbcTemplate db;
    private final Eligibility eligibility;

    ClaimsController(JdbcTemplate db, Eligibility eligibility) { this.db=db; this.eligibility=eligibility; }

    record PolicyRequest(@NotNull UUID productId) {}
    record Draft(@NotNull UUID policyId,@NotNull @PastOrPresent LocalDate incidentOn,
                 @NotBlank @Size(max=2000) String description,@NotNull @Positive @Digits(integer=12,fraction=2) BigDecimal amount) {}
    record Assignment(@NotNull UUID officerId) {}
    record Decision(@Pattern(regexp="APPROVED|PARTIALLY_APPROVED|REJECTED") @NotNull String status,
                    @PositiveOrZero @Digits(integer=12,fraction=2) BigDecimal amount,
                    @NotBlank @Size(max=2000) String reason) {}
    record Reason(@NotBlank @Size(max=2000) String reason) {}
    record Product(@NotBlank @Size(max=120) String name,
                   @NotNull @Pattern(regexp="HEALTH|MOTOR|TRAVEL|HOME") String category,
                   @NotBlank @Size(max=1000) String description,
                   @NotNull @Positive @Digits(integer=12,fraction=2) BigDecimal coverage,
                   @NotNull @Positive @Digits(integer=12,fraction=2) BigDecimal premium,
                   @NotNull @PositiveOrZero @Digits(integer=12,fraction=2) BigDecimal deductible,
                   @Min(0) @Max(3650) int waitingDays,@Min(1) @Max(3650) int durationDays,
                   @NotBlank @Size(max=60) String requiredDocument,@NotBlank @Size(max=250) String exclusion) {}

    @GetMapping("/products") List<Map<String,Object>> products() {
        return db.queryForList("select * from insurance_products order by category,name");
    }

    @PostMapping("/products") @Transactional @ResponseStatus(CREATED)
    Map<String,Object> createProduct(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Product item) {
        allow(jwt,"ADMIN");
        require(item.deductible().compareTo(item.coverage())<0 && item.waitingDays()<item.durationDays(),
            BAD_REQUEST,"Deductible and waiting period must be within product limits");
        UUID id=UUID.randomUUID();
        db.update("insert into insurance_products values (?,?,?,?,?,?,?,?,?,?,?)",id,item.name(),item.category(),item.description(),
            item.coverage(),item.premium(),item.deductible(),item.waitingDays(),item.durationDays(),item.requiredDocument(),item.exclusion());
        audit(db,jwt,"PRODUCT_CREATED",id,item.name());
        return one(db,"select * from insurance_products where id=?",id);
    }

    private static final String POLICIES = """
        select p.id,p.customer_id,p.product_id,p.starts_on,p.expires_on,p.coverage,p.remaining,p.premium,
        case when p.status='ACTIVE' and p.expires_on<current_date then 'EXPIRED' else p.status end status,
        b.name,b.category,b.required_document,b.waiting_days,b.deductible,b.exclusion
        from insurance_policies p join insurance_products b on b.id=p.product_id
        """;

    @GetMapping("/policies") List<Map<String,Object>> policies(@AuthenticationPrincipal Jwt jwt) {
        allow(jwt,"CUSTOMER");
        return db.queryForList(POLICIES+" where p.customer_id=? order by p.starts_on desc",actor(jwt));
    }

    @GetMapping("/policies/{id}") Map<String,Object> policy(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"CUSTOMER");
        return one(db,POLICIES+" where p.id=? and p.customer_id=?",id,actor(jwt));
    }

    @PostMapping("/policies") @Transactional @ResponseStatus(CREATED)
    Map<String,Object> activate(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody PolicyRequest request) {
        allow(jwt,"CUSTOMER");
        var product=one(db,"select * from insurance_products where id=?",request.productId());
        UUID id=UUID.randomUUID();
        LocalDate today=LocalDate.now(ZoneOffset.UTC);
        db.update("insert into insurance_policies values (?,?,?,?,?,?,?,?,?)",id,actor(jwt),request.productId(),today,
            today.plusDays(((Number)product.get("duration_days")).intValue()-1),product.get("coverage"),product.get("coverage"),
            product.get("premium"),"ACTIVE");
        audit(db,jwt,"POLICY_ACTIVATED",id,"Simulated policy activation");
        sendNotification(db,actor(jwt),"Your simulated policy is active.");
        return policy(jwt,id);
    }

    @PostMapping("/policies/{id}/cancel") @Transactional
    Map<String,Object> cancelPolicy(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"CUSTOMER");
        var row=one(db,"select * from insurance_policies where id=? and customer_id=? for update",id,actor(jwt));
        require("ACTIVE".equals(row.get("status")) &&
            !LocalDate.parse(row.get("expires_on").toString()).isBefore(LocalDate.now(ZoneOffset.UTC)),
            CONFLICT,"Only active policies can be cancelled");
        db.update("update insurance_policies set status='CANCELLED' where id=?",id);
        audit(db,jwt,"POLICY_CANCELLED",id,"Simulated policy cancelled");
        sendNotification(db,actor(jwt),"Your simulated policy was cancelled.");
        return policy(jwt,id);
    }

    static final String CLAIMS = """
        select c.*,b.category,b.name product_name,b.required_document
        from claims c join insurance_policies p on p.id=c.policy_id
        join insurance_products b on b.id=p.product_id
        """;

    @GetMapping("/claims")
    List<Map<String,Object>> claims(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue="0") int page,@RequestParam(required=false) String status) {
        require(page>=0 && page<=10000,BAD_REQUEST,"Invalid page");
        var args = new ArrayList<>();
        String filter = switch(role(jwt)) {
            case "CUSTOMER" -> { args.add(actor(jwt)); yield "c.customer_id=?"; }
            case "CLAIMS_OFFICER" -> { args.add(actor(jwt)); yield "c.officer_id=?"; }
            case "FRAUD_ANALYST" -> "exists(select 1 from fraud_alerts a where a.claim_id=c.id)";
            default -> "c.status<>'DRAFT'";
        };
        if (status!=null) { filter+=" and c.status=?"; args.add(status); }
        args.add(page*25);
        return db.queryForList(CLAIMS+" where "+filter+" order by c.created_at desc,c.id limit 25 offset ?",args.toArray());
    }

    @GetMapping("/claims/{id}") Map<String,Object> claim(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        access(jwt,id,false);
        return one(db,CLAIMS+" where c.id=?",id);
    }

    @GetMapping("/claims/{id}/timeline") List<Map<String,Object>> timeline(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        access(jwt,id,false);
        return db.queryForList("select status,reason,created_at from claim_status_history where claim_id=? order by id",id);
    }

    @GetMapping("/claims/{id}/eligibility") List<Map<String,Object>> eligibility(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"ADMIN","CLAIMS_OFFICER");
        access(jwt,id,false);
        return db.queryForList("select * from claim_rule_results where claim_id=? order by rule_id",id);
    }

    @PostMapping("/claims") @Transactional @ResponseStatus(CREATED)
    Map<String,Object> draft(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Draft request) {
        policy(jwt,request.policyId());
        UUID id=UUID.randomUUID();
        db.update("insert into claims(id,customer_id,policy_id,incident_on,description,amount,status) values (?,?,?,?,?,?,'DRAFT')",
            id,actor(jwt),request.policyId(),request.incidentOn(),request.description(),request.amount());
        history(id,jwt,"DRAFT","Draft created");
        return claim(jwt,id);
    }

    @PostMapping("/claims/{id}/submit") @Transactional
    Map<String,Object> submit(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"CUSTOMER");
        var claim=access(jwt,id,true);
        checkState(claim,"DRAFT","ADDITIONAL_INFORMATION_REQUIRED");
        eligibility.evaluate(id,claim);
        UUID officer=(UUID)claim.get("officer_id");
        if (officer==null) {
            officer=db.query("select u.id from users u where u.role='CLAIMS_OFFICER' order by (select count(*) from claims c where c.officer_id=u.id and c.status in ('SUBMITTED','DOCUMENT_VERIFICATION','UNDER_REVIEW','FRAUD_REVIEW','ADDITIONAL_INFORMATION_REQUIRED')),u.id limit 1",
                (rs,n)->rs.getObject(1,UUID.class)).stream().findFirst().orElse(null);
        }
        db.update("update claims set submitted_at=coalesce(submitted_at,current_timestamp),officer_id=? where id=?",officer,id);
        db.update("delete from processing_jobs where claim_id=?",id);
        db.update("insert into processing_jobs(claim_id,state) values (?,'PENDING')",id);
        transition(id,jwt,claim,"SUBMITTED","Claim submitted for processing");
        if (officer!=null && claim.get("officer_id")==null) audit(db,jwt,"CLAIM_ASSIGNED",id,officer.toString());
        return claim(jwt,id);
    }

    @PostMapping("/claims/{id}/assign") @Transactional
    Map<String,Object> assign(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@Valid @RequestBody Assignment request) {
        allow(jwt,"ADMIN");
        var claim=access(jwt,id,true);
        checkState(claim,"SUBMITTED","DOCUMENT_VERIFICATION","UNDER_REVIEW","ADDITIONAL_INFORMATION_REQUIRED","FRAUD_REVIEW");
        one(db,"select id from users where id=? and role='CLAIMS_OFFICER'",request.officerId());
        db.update("update claims set officer_id=? where id=?",request.officerId(),id);
        audit(db,jwt,"CLAIM_ASSIGNED",id,request.officerId().toString());
        sendNotification(db,request.officerId(),"A claim has been assigned to you.");
        return claim(jwt,id);
    }

    @PostMapping("/claims/{id}/request-information") @Transactional
    Map<String,Object> requestInfo(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@Valid @RequestBody Reason request) {
        allow(jwt,"CLAIMS_OFFICER","ADMIN");
        var claim=access(jwt,id,true);
        checkState(claim,"UNDER_REVIEW");
        transition(id,jwt,claim,"ADDITIONAL_INFORMATION_REQUIRED",request.reason());
        return claim(jwt,id);
    }

    @PostMapping("/claims/{id}/decision") @Transactional
    Map<String,Object> decide(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@Valid @RequestBody Decision request) {
        allow(jwt,"CLAIMS_OFFICER","ADMIN");
        var claim=access(jwt,id,true);
        checkState(claim,"UNDER_REVIEW");
        var amount=request.amount()==null ? BigDecimal.ZERO : request.amount();
        var requested=(BigDecimal)claim.get("amount");
        var policy=one(db,"select p.remaining,(select b.deductible from insurance_products b where b.id=p.product_id) deductible from insurance_policies p where p.id=? for update",claim.get("policy_id"));
        BigDecimal eligible=Eligibility.afterDeductible(requested,(BigDecimal)policy.get("deductible"));
        boolean valid=switch(request.status()) {
            case "REJECTED" -> amount.signum()==0;
            case "APPROVED" -> amount.signum()>0 && amount.compareTo(eligible)==0;
            default -> amount.signum()>0 && amount.compareTo(eligible)<0;
        };
        require(valid,BAD_REQUEST,"Decision amount must match the decision type and deductible");
        if(amount.signum()>0) {
            var reserved=db.queryForObject("""
                select coalesce(sum(approved),0) from claims
                where policy_id=? and status in ('APPROVED','PARTIALLY_APPROVED')
                """,BigDecimal.class,claim.get("policy_id"));
            var available=((BigDecimal)policy.get("remaining")).subtract(reserved);
            require(amount.compareTo(available)<=0,CONFLICT,"Insufficient unreserved policy coverage");
        }
        db.update("update claims set approved=?, decided_at=current_timestamp where id=?",amount,id);
        transition(id,jwt,claim,request.status(),request.reason());
        return claim(jwt,id);
    }

    @PostMapping("/claims/{id}/settle") @Transactional
    Map<String,Object> settle(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"ADMIN","CLAIMS_OFFICER");
        var claim=access(jwt,id,true);
        checkState(claim,"APPROVED","PARTIALLY_APPROVED");
        Object amount=claim.get("approved");
        int changed=db.update("update insurance_policies set remaining=remaining-? where id=? and remaining>=?",amount,claim.get("policy_id"),amount);
        require(changed==1,CONFLICT,"Insufficient remaining coverage");
        transition(id,jwt,claim,"SETTLED","Simulated settlement completed");
        return claim(jwt,id);
    }

    Map<String,Object> access(Jwt jwt,UUID id,boolean lock) {
        var claim=one(db,"select * from claims where id=?"+(lock?" for update":""),id);
        boolean allowed=switch(role(jwt)) {
            case "CUSTOMER" -> actor(jwt).equals(claim.get("customer_id"));
            case "CLAIMS_OFFICER" -> actor(jwt).equals(claim.get("officer_id"));
            case "FRAUD_ANALYST" -> !db.queryForList("select id from fraud_alerts where claim_id=?",id).isEmpty();
            default -> !"DRAFT".equals(claim.get("status"));
        };
        require(allowed,NOT_FOUND,"Claim not found");
        return claim;
    }

    static void checkState(Map<String,Object> claim,String... expected) {
        require(List.of(expected).contains(claim.get("status")),CONFLICT,"Action unavailable in this claim status");
    }

    void transition(UUID id,Jwt jwt,Map<String,Object> claim,String next,String reason) {
        db.update("update claims set status=?,reason=? where id=?",next,reason,id);
        history(id,jwt,next,reason);
        audit(db,jwt,"CLAIM_STATUS",id,claim.get("status")+" → "+next);
        sendNotification(db,claim.get("customer_id"),"Claim "+id.toString().substring(0,8)+" · "+next.replace('_',' '));
    }

    private void history(UUID id,Jwt jwt,String status,String reason) {
        db.update("insert into claim_status_history(claim_id,actor_id,status,reason) values (?,?,?,?)",
            id,jwt==null?null:actor(jwt),status,reason);
    }
}
