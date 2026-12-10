package com.claimiq;

import static com.claimiq.Support.*;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class Processing {
    private final JdbcTemplate db;
    private final EvidenceStore storage;
    private final ClaimsController claims;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final String base;
    private final String key;
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    Processing(JdbcTemplate db,EvidenceStore storage,ClaimsController claims,TransactionTemplate tx,ObjectMapper json,
               @Value("${claimiq.ai-url}") String base,@Value("${claimiq.ai-key}") String key) {
        this.db=db; this.storage=storage; this.claims=claims; this.tx=tx; this.json=json; this.base=base; this.key=key;
    }

    @Scheduled(fixedDelay=3000)
    void process() {
        var jobs=db.queryForList("""
            select claim_id from processing_jobs
            where state in ('PENDING','PROCESSING') and run_after<=current_timestamp
            order by run_after limit 1
            """);
        if(jobs.isEmpty()) return;
        UUID id=(UUID)jobs.getFirst().get("claim_id");
        var lease=OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(15);
        if(db.update("""
            update processing_jobs set state='PROCESSING',attempts=attempts+1,run_after=?
            where claim_id=? and state in ('PENDING','PROCESSING') and run_after<=current_timestamp
            """,lease,id)!=1) return;
        try { assess(id); }
        catch(InterruptedException exception) { Thread.currentThread().interrupt(); }
        catch(Exception exception) { retry(id); }
    }

    private void assess(UUID id) throws Exception {
        tx.executeWithoutResult(s->{
            var row=one(db,"select * from claims where id=? for update",id);
            if("SUBMITTED".equals(row.get("status"))) claims.transition(id,null,row,"DOCUMENT_VERIFICATION","Evidence processing started");
        });
        var claim=one(db,"select * from claims where id=?",id);
        var policy=one(db,"""
            select p.*,b.required_document from insurance_policies p join insurance_products b on b.id=p.product_id where p.id=?
            """,claim.get("policy_id"));
        var files=db.queryForList("select * from claim_documents where claim_id=?",id);
        boolean duplicate=false;
        boolean mismatch=false;
        BigDecimal total=BigDecimal.ZERO;
        boolean foundTotal=false;
        for(var file:files) {
            String extraction=(String)file.get("extraction");
            if(extraction==null) {
                var response=call("/ocr?mime="+URLEncoder.encode(file.get("mime").toString(),StandardCharsets.UTF_8),
                    storage.read((UUID)file.get("id")),file.get("mime").toString(),true);
                var fields=response.path("fields");
                extraction=fields.isObject()?fields.toString():"{}";
                db.update("update claim_documents set extraction=? where id=? and reviewed=false",extraction,file.get("id"));
            }
            duplicate |= db.queryForObject("select count(*) from claim_documents where digest=? and claim_id<>?",
                    Integer.class,file.get("digest"),id)>0;
            String amount=json.readTree(extraction).path("total").asText("").replace(",","");
            if(amount.matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) {
                total=total.add(new BigDecimal(amount));
                foundTotal=true;
            }
        }
        if(foundTotal) mismatch=total.subtract((BigDecimal)claim.get("amount")).abs().compareTo(BigDecimal.ONE)>0;
        var today=LocalDate.now(ZoneOffset.UTC);
        int previous=db.queryForObject("""
            select count(*) from claims where customer_id=? and id<>? and submitted_at<?
            """,Integer.class,claim.get("customer_id"),id,claim.get("submitted_at"));
        int threshold=db.queryForObject("select setting_value from settings where name='high_risk'",Integer.class);
        var features=Map.of("amount",claim.get("amount"),"coverage",policy.get("coverage"),
            "policy_age",Math.max(0,ChronoUnit.DAYS.between(LocalDate.parse(policy.get("starts_on").toString()),today)),
            "previous_claims",previous,"duplicate",duplicate,"invoice_mismatch",mismatch,
            "missing",files.stream().anyMatch(file->file.get("kind").equals(policy.get("required_document")))?0:1,
            "submission_delay",Math.max(0,ChronoUnit.DAYS.between(LocalDate.parse(claim.get("incident_on").toString()),today)),
            "high_threshold",threshold);
        var score=call("/risk",json.writeValueAsBytes(features),"application/json",false);
        int risk=score.path("score").asInt(-1);
        if(risk<0 || risk>100) throw new IllegalStateException("Invalid risk response");
        tx.executeWithoutResult(s->{
            var locked=one(db,"select * from claims where id=? for update",id);
            if(!"DOCUMENT_VERIFICATION".equals(locked.get("status"))) {
                db.update("update processing_jobs set state='DONE' where claim_id=? and state='PROCESSING'",id);
                return;
            }
            db.update("delete from fraud_assessments where claim_id=?",id);
            db.update("insert into fraud_assessments values (?,?)",id,score.toString());
            db.update("update claims set risk_score=? where id=?",risk,id);
            if(risk>=threshold) {
                if(db.update("update fraud_alerts set status='OPEN' where claim_id=?",id)==0)
                    db.update("insert into fraud_alerts values (?,?,'OPEN')",UUID.randomUUID(),id);
            }
            audit(db,null,"FRAUD_ASSESSED",id,score.path("model_version").asText());
            claims.transition(id,null,locked,risk>=threshold?"FRAUD_REVIEW":"UNDER_REVIEW",
                risk>=threshold?"Fraud analyst review requested":"Evidence processing completed");
            db.update("update processing_jobs set state='DONE' where claim_id=?",id);
        });
    }

    private JsonNode call(String route,byte[] body,String type,boolean tolerateUnreadable) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base+route)).timeout(Duration.ofSeconds(28))
            .header("X-Service-Key",key).header("Content-Type",type).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofString());
        if(tolerateUnreadable && response.statusCode()==422) return json.readTree("{\"fields\":{\"ocr_error\":\"Manual review required\"}}");
        if(response.statusCode()!=200) throw new IllegalStateException("Processing service returned "+response.statusCode());
        return json.readTree(response.body());
    }

    private void retry(UUID id) {
        tx.executeWithoutResult(s->{
            var claim=one(db,"select * from claims where id=? for update",id);
            var job=one(db,"select * from processing_jobs where claim_id=? for update",id);
            int attempts=((Number)job.get("attempts")).intValue();
            if(!"PROCESSING".equals(job.get("state"))) return;
            if(attempts<3) {
                db.update("update processing_jobs set state='PENDING',run_after=? where claim_id=?",
                    OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(5L*attempts),id);
            } else {
                db.update("update processing_jobs set state='PENDING_MANUAL' where claim_id=?",id);
                if("DOCUMENT_VERIFICATION".equals(claim.get("status")))
                    claims.transition(id,null,claim,"UNDER_REVIEW","Automated assessment pending. Manual review is available.");
                audit(db,null,"PROCESSING_UNAVAILABLE",id,"Retry limit reached");
            }
        });
    }
}
