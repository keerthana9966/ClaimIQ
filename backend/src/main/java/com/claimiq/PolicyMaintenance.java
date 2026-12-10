package com.claimiq;

import static com.claimiq.Support.*;
import java.time.*;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class PolicyMaintenance {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    PolicyMaintenance(JdbcTemplate db,TransactionTemplate tx) { this.db=db; this.tx=tx; }

    @Scheduled(fixedDelay=3600000,initialDelay=15000)
    void expireAndRemind() {
        var today=LocalDate.now(ZoneOffset.UTC);
        var candidates=db.queryForList("""
            select id from insurance_policies p where status='ACTIVE' and expires_on<=?
            and (expires_on<? or not exists(select 1 from policy_notices n where n.policy_id=p.id and n.event_type='EXPIRY_REMINDER'))
            order by expires_on limit 500
            """,today.plusDays(7),today);
        for(var candidate:candidates) {
            UUID id=(UUID)candidate.get("id");
            tx.executeWithoutResult(status->{
                var row=one(db,"select * from insurance_policies where id=? for update",id);
                if(!"ACTIVE".equals(row.get("status"))) return;
                LocalDate expiration=LocalDate.parse(row.get("expires_on").toString());
                String kind=expiration.isBefore(today)?"EXPIRED":"EXPIRY_REMINDER";
                if(db.queryForObject("select count(*) from policy_notices where policy_id=? and event_type=?",Integer.class,id,kind)>0)
                    return;
                db.update("insert into policy_notices values (?,?)",id,kind);
                if(kind.equals("EXPIRED")) {
                    db.update("update insurance_policies set status='EXPIRED' where id=?",id);
                    audit(db,null,"POLICY_EXPIRED",id,"Coverage window ended");
                }
                sendNotification(db,row.get("customer_id"),"Policy "+id.toString().substring(0,8)+
                    (kind.equals("EXPIRED")?" expired on ":" expires on ")+expiration+".");
            });
        }
    }
}
