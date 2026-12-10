package com.claimiq;

import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
class AuthRateLimit {
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
        local count=redis.call('INCR',KEYS[1])
        if count==1 then redis.call('EXPIRE',KEYS[1],90) end
        return count
        """,Long.class);
    private final StringRedisTemplate redis;
    private final boolean distributed;
    private final Map<String,Integer> attempts=new HashMap<>();
    private long minute;

    AuthRateLimit(StringRedisTemplate redis,@Value("${REDIS_RATE_LIMIT:false}") boolean distributed) {
        this.redis=redis; this.distributed=distributed;
    }

    boolean allow(String address, boolean refresh) {
        int maximum=refresh?120:40;
        String bucket=(refresh?"refresh:":"password:")+Support.digest(address);
        long now=Instant.now().getEpochSecond()/60;
        if(distributed) {
            try {
                Long count=redis.execute(INCREMENT,List.of("claimiq:auth:"+now+":"+bucket));
                return count!=null && count<=maximum;
            } catch(DataAccessException error) {
                return local(bucket,now,maximum);
            }
        }
        return local(bucket,now,maximum);
    }

    private synchronized boolean local(String address,long now,int maximum) {
        if(now!=minute) { attempts.clear(); minute=now; }
        if(attempts.size()>=10_000 && !attempts.containsKey(address)) return false;
        return attempts.merge(address,1,Integer::sum)<=maximum;
    }
}
