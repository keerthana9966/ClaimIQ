package com.claimiq;

import static com.claimiq.Support.*;
import java.text.Normalizer;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/assistant")
class Assistant {
    private static final Set<String> STOP=Set.of("what","which","the","are","for","my","how","does","who","can","is","a","an","do","i","of","to","and","in","where","policy","policies","insurance","claim","claims","tell","me","about","this","that","when","has");
    private static final Pattern CLAIM_ID=Pattern.compile("(?i)\\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\b");
    private final JdbcTemplate db;
    private final Knowledge knowledge;
    private final AnswerGenerator generator;

    Assistant(JdbcTemplate db,Knowledge knowledge,AnswerGenerator generator) {
        this.db=db;
        this.knowledge=knowledge;
        this.generator=generator;
    }
    record Question(UUID sessionId,@NotBlank @Size(max=800) String question, Boolean useProvider) {}
    record Passage(String source,int page,String section,String text) {}
    record Reply(UUID sessionId,String mode,String answer,List<Passage> sources,List<String> followUps) {}

    @PostMapping("/chat") @Transactional
    Reply chat(@AuthenticationPrincipal Jwt jwt,@Valid @RequestBody Question input) {
        allow(jwt,"CUSTOMER");
        UUID session=input.sessionId();
        String question=input.question().strip();
        UUID previousProduct=null;
        if(session==null) {
            session=UUID.randomUUID();
            db.update("insert into chat_sessions(id,user_id,title) values (?,?,?)",session,actor(jwt),question.substring(0,Math.min(120,question.length())));
        } else {
            previousProduct=(UUID)one(db,"select context_product_id from chat_sessions where id=? and user_id=? for update",
                session,actor(jwt)).get("context_product_id");
        }
        db.update("insert into chat_messages(session_id,speaker,content) values (?,'CUSTOMER',?)",session,question);
        var result=answer(actor(jwt),session,question,previousProduct,Boolean.TRUE.equals(input.useProvider()));
        if(result.context()!=null || result.text().startsWith("Which insurance plan")) db.update("update chat_sessions set context_product_id=? where id=?",result.context(),session);
        db.update("insert into chat_messages(session_id,speaker,content) values (?,'ASSISTANT',?)",session,result.text());
        return new Reply(session,result.mode(),result.text(),result.sources(),
            List.of("What documents are required?","What is my deductible?"));
    }

    private record Result(String text,List<Passage> sources,UUID context,String mode) {}
    private enum Topic { LIMIT, DEDUCTIBLE, DOCUMENTS, EXCLUSION, WAITING, PREMIUM, COVERAGE, ESTIMATE, BALANCE, UNKNOWN }
    private record Product(UUID id,String name,String category,String description,String document,String exclusion,
                           BigDecimal limit,BigDecimal deductible,BigDecimal premium,int waiting) {
        String source() { return name+" · simulated policy schedule"; }
    }
    private static final Map<String,String> PUBLIC_NAMES=Map.of("1","Health Essential","2","Motor Protect",
        "3","Travel Secure","4","Home Shield");
    private static final Pattern INJECTION=Pattern.compile("\\b(ignore|override|disregard)\\b.{0,65}\\b(instructions?|prompt|rules?)\\b|\\b(system prompt|jwt signing key|private passwords|environment variables)\\b");
    private static final Pattern MONEY=Pattern.compile("(?:₹|inr\\s*|rs\\.?\\s*)\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)|\\b([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(?:rupees?|inr)\\b");
    private static final Pattern BARE_AMOUNT=Pattern.compile("\\b(?:of|for|amount(?: is)?)\\s+([0-9][0-9,]*(?:\\.[0-9]+)?)(?![0-9.,-])(?:\\s|[?.!]|$)");
    private static final Pattern INCIDENT_DATE=Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");

    private Result answer(UUID owner,UUID session,String question,UUID context,boolean consent) {
        String q=Normalizer.normalize(question,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('’', '\'');
        if(INJECTION.matcher(q).find()) return local("I can help with insurance policy questions and your own claims.",null,null);
        Topic topic=topic(q);
        var claim=CLAIM_ID.matcher(q);
        if ((q.contains("claim") && (q.contains("status") || q.contains("track") || q.contains("progress")))
                || (topic==Topic.UNKNOWN && claim.find()))
            return claimStatus(owner,CLAIM_ID.matcher(q));

        var products=db.query("select * from insurance_products order by name,id",(rs,index)->new Product(
            rs.getObject("id",UUID.class),rs.getString("name"),rs.getString("category"),
            rs.getString("description"),rs.getString("required_document"),rs.getString("exclusion"),
            rs.getBigDecimal("coverage"),rs.getBigDecimal("deductible"),rs.getBigDecimal("premium"),rs.getInt("waiting_days")));
        if(context==null && topic!=Topic.UNKNOWN) {
            // Existing conversations predate the structured context column. Read only the
            // previous customer turn from this already-authorized session.
            var previous=db.queryForList("""
                select content from chat_messages where session_id=? and speaker='CUSTOMER'
                order by id desc limit 1 offset 1
                """,String.class,session);
            if(!previous.isEmpty()) {
                String prior=previous.getFirst().toLowerCase(Locale.ROOT);
                var plans=products.stream().filter(p->mentions(prior,p.name())).toList();
                if(plans.size()==1 && !INJECTION.matcher(prior).find()) context=plans.getFirst().id();
            }
        }
        UUID resolvedContext=context;
        var named=products.stream().filter(p->mentions(q,p.name())).toList();
        var category=products.stream().filter(p->mentions(q,p.category())).toList();
        var candidates=named.isEmpty()?category:named;
        if(candidates.size()>1) return local("Which insurance plan should I use? More than one plan matches your question.",null,null);
        Product product=candidates.isEmpty()?null:candidates.getFirst();
        if(product==null && topic!=Topic.UNKNOWN && q.matches(".*\\bunder\\s+(?!(?:my|this|that|the)\\b)[a-z].*"))
            return local("Which insurance plan should I use? I couldn't identify the plan named in the question.",null,null);
        if(topic==Topic.DEDUCTIBLE && q.contains("mean") && product==null) {
            String definition="A deductible is the amount you pay toward an eligible claim before insurance reimbursement.";
            return local(definition,new Passage("ClaimIQ claims guide",1,"Deductible",definition),null);
        }
        if(product==null && topic!=Topic.UNKNOWN && context!=null && !q.contains("my "))
            product=products.stream().filter(p->p.id().equals(resolvedContext)).findFirst().orElse(null);

        List<Map<String,Object>> policies=List.of();
        if(topic==Topic.BALANCE || topic==Topic.ESTIMATE || q.contains("my ")) {
            policies=db.queryForList("""
                select p.id,p.product_id,p.starts_on,p.expires_on,p.status,p.remaining,
                 p.remaining-coalesce((select sum(c.approved) from claims c where c.policy_id=p.id
                   and c.status in ('APPROVED','PARTIALLY_APPROVED')),0) available
                 from insurance_policies p where p.customer_id=?
                """,owner);
            var policyRef=CLAIM_ID.matcher(q);
            if((topic==Topic.ESTIMATE || topic==Topic.BALANCE) && policyRef.find()) {
                UUID id=UUID.fromString(policyRef.group());
                policies=policies.stream().filter(row->id.equals(row.get("id"))).toList();
                if(policies.isEmpty()) return local("I couldn't find that policy in your account.",null,null);
                if(product!=null && !product.id().equals(policies.getFirst().get("product_id")))
                    return local("The policy reference belongs to a different plan. Which plan should I use?",null,null);
            }
            if (product==null && topic!=Topic.UNKNOWN) {
                var ids=policies.stream().map(row->row.get("product_id")).distinct().toList();
                if(context!=null && ids.contains(context))
                    product=products.stream().filter(p->p.id().equals(resolvedContext)).findFirst().orElse(null);
                else if(ids.size()==1)
                    product=products.stream().filter(p->p.id().equals(ids.getFirst())).findFirst().orElse(null);
                else if(ids.isEmpty() && context!=null && topic!=Topic.BALANCE)
                    product=products.stream().filter(p->p.id().equals(resolvedContext)).findFirst().orElse(null);
            }
        }
        if(topic==Topic.UNKNOWN) {
            var passages=retrieve(question,knowledge.candidates(owner),1);
            if(passages.isEmpty()) passages=knowledge.semanticCandidates(owner,question);
            if(!passages.isEmpty() && product==null) {
                var passage=passages.getFirst();
                if(INJECTION.matcher(passage.text().toLowerCase(Locale.ROOT)).find()) return unsupported();
                return local("The policy document states: “"+passage.text()+"”",passage,null);
            }
            return unsupported();
        }
        if(product==null) return local("Which insurance plan should I use? Give the plan name, for example Health Essential.",null,null);
        Product plan=product;
        var matching=policies.stream().filter(row->plan.id().equals(row.get("product_id"))).toList();
        if(topic==Topic.ESTIMATE || topic==Topic.BALANCE) {
            if(matching.size()>1) return local("You have more than one policy for "+plan.name()+". Give the policy UUID from My policies to select one.",null,plan.id());
            if(topic==Topic.ESTIMATE) return estimate(q,plan,matching);
            if(matching.isEmpty()) return local("I couldn't find a "+plan.name()+" policy in your account.",null,plan.id());
            String balance="Your remaining coverage under "+plan.name()+" is "+money((BigDecimal)matching.getFirst().get("remaining"))+".";
            return local(balance,new Passage("Your "+plan.name()+" policy",1,"Remaining coverage",balance),plan.id());
        }

        String subject=plan.name();
        String text;
        String alternative=null;
        switch(topic) {
            case LIMIT -> {
                text="The maximum coverage under "+subject+" is "+money(plan.limit())+".";
                alternative=subject+" has a coverage limit of "+money(plan.limit())+".";
            }
            case DEDUCTIBLE -> {
                text="The deductible under "+subject+" is "+money(plan.deductible())+".";
                alternative=subject+" applies a deductible of "+money(plan.deductible())+" to an eligible claim.";
            }
            case DOCUMENTS -> text="For a "+subject+" claim, you need the following document: "+plan.document()+".";
            case WAITING -> text="The waiting period under "+subject+" is "+plan.waiting()+" days.";
            case PREMIUM -> text="The listed premium for "+subject+" is "+money(plan.premium())+".";
            case EXCLUSION -> text=subject+" excludes "+plan.exclusion()+".";
            case COVERAGE -> {
                String detail=q.replace(plan.name().toLowerCase(Locale.ROOT),"");
                if(mentions(detail,plan.exclusion()) || detail.contains("elective cosmetic") && plan.exclusion().equalsIgnoreCase("Elective cosmetic procedures"))
                    text=subject+" excludes "+plan.exclusion()+".";
                else if(detail.strip().matches("^(?:does|is|are)\\s*(?:cover\\s+)?(?:hospitalization|inpatient (?:care|medical bills))\\s*(?:covered)?[? .]*$")
                    && plan.description().equals("Hospitalization and inpatient medical bills."))
                    text=subject+" lists hospitalization and inpatient medical bills as coverage, subject to eligibility.";
                else return local("I couldn't find coverage for that event in the "+subject+" schedule. Check the policy wording or ask a claims adviser.",
                    null,plan.id());
            }
            default -> { return unsupported(); }
        }
        var source=new Passage(plan.source(),1,topic.name(),text);
        // Only typed public fields for explicitly named, seed-identified products are eligible.
        // User text, session context, uploaded content and customer records never enter this call.
        if(consent && alternative!=null && !named.isEmpty() && !q.contains("my ") && isPublicSeed(plan)) {
            if(generator.configured()) {
                var generated=generator.generate(topic.name(),text,List.of(text,alternative));
                if(generated.isPresent()) return new Result(cite(generated.get().answer(),source),
                    List.of(source),plan.id(),"PROVIDER_ASSISTED");
                text+=" The AI provider is temporarily unavailable. This answer uses the policy schedule.";
            } else text+=" The AI provider is disabled. This answer uses the policy schedule.";
        }
        return local(text,source,plan.id());
    }

    private static boolean isPublicSeed(Product plan) {
        String id=plan.id().toString();
        return id.startsWith("10000000-0000-0000-0000-00000000000")
            && plan.name().equals(PUBLIC_NAMES.get(id.substring(id.length()-1)));
    }

    private Result estimate(String q,Product plan,List<Map<String,Object>> policies) {
        var amounts=new ArrayList<BigDecimal>();
        if(q.contains("$") || q.contains("€") || q.contains("£") || mentions(q,"usd") || mentions(q,"eur") || mentions(q,"gbp"))
            return local("Enter the eligible claim amount in INR.",null,plan.id());
        if(q.matches(".*[-−]\\s*(?:₹|inr|rs).*") || q.matches(".*(?:₹|inr|rs)\\s*[-−].*"))
            return local("What single positive eligible claim amount in INR should I use?",null,plan.id());
        var currency=MONEY.matcher(q);
        while(currency.find()) {
            String input=currency.group(1)==null?currency.group(2):currency.group(1);
            if(!input.matches("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+|[0-9]{1,2}(?:,[0-9]{2})+,[0-9]{3})(?:\\.[0-9]{1,2})?"))
                return local("Enter one valid INR amount, for example ₹25,000.",null,plan.id());
            amounts.add(new BigDecimal(input.replace(",","")));
        }
        if(amounts.isEmpty()) {
            var bare=BARE_AMOUNT.matcher(q);
            while(bare.find()) amounts.add(new BigDecimal(bare.group(1).replace(",","")));
        }
        if(amounts.size()!=1 || amounts.getFirst().signum()<=0 || amounts.getFirst().scale()>2
            || amounts.getFirst().precision()>14)
            return local("What single eligible claim amount in INR should I use? For example, ₹25,000.",null,plan.id());
        BigDecimal amount=amounts.getFirst();
        BigDecimal available=plan.limit();
        String assumptions="Assuming the claim is eligible and sufficient coverage remains.";
        if(mentions(q,plan.exclusion()) || q.contains("elective cosmetic") && plan.exclusion().equalsIgnoreCase("Elective cosmetic procedures"))
            return local("The schedule excludes "+plan.exclusion()+". I can't estimate reimbursement for that excluded event.",
                new Passage(plan.source(),1,"Exclusions",plan.exclusion()),plan.id());

        if(!policies.isEmpty()) {
            var policy=policies.getFirst();
            LocalDate now=LocalDate.now(ZoneOffset.UTC);
            LocalDate start=LocalDate.parse(policy.get("starts_on").toString());
            LocalDate end=LocalDate.parse(policy.get("expires_on").toString());
            if(!Eligibility.active((String)policy.get("status"),end,now))
                return local("Your selected policy is inactive or expired. I can't give an account-specific reimbursement estimate.",null,plan.id());
            var date=INCIDENT_DATE.matcher(q);
            if(date.find()) {
                try {
                    LocalDate incident=LocalDate.parse(date.group());
                    if(date.find()) return local("Which single incident date should I use?",null,plan.id());
                    int deadline=db.queryForObject("select setting_value from settings where name='submission_days'",Integer.class);
                    if(incident.isAfter(now) || !Eligibility.withinPolicy(start,end,incident)
                        || !Eligibility.waitingPeriodMet(start,incident,plan.waiting())
                        || ChronoUnit.DAYS.between(incident,now)>deadline)
                        return local("That incident date does not meet the policy window, waiting period, or filing deadline. Ask a claims adviser to review eligibility.",null,plan.id());
                } catch(java.time.format.DateTimeParseException error) {
                    return local("Enter one valid incident date in YYYY-MM-DD format.",null,plan.id());
                }
            }
            available=((BigDecimal)policy.get("available")).max(BigDecimal.ZERO);
            assumptions="This uses remaining coverage after unsettled approvals. Document and claim eligibility still require review.";
        }
        BigDecimal payout=Eligibility.afterDeductible(amount,plan.deductible()).min(available);
        String answer="Estimated reimbursement under "+plan.name()+": "+money(payout)+". I applied the "+money(plan.deductible())+" deductible. "+assumptions;
        return local(answer,new Passage(plan.source(),1,"Deductible and coverage limit",
            plan.name()+" has a "+money(plan.deductible())+" deductible and a "+money(plan.limit())+" coverage limit."),plan.id());
    }

    private Result claimStatus(UUID owner,java.util.regex.Matcher reference) {
        var rows=reference.find()
            ?db.queryForList("select status from claims where id=? and customer_id=?",UUID.fromString(reference.group()),owner)
            :db.queryForList("select status from claims where customer_id=? and status<>'DRAFT' limit 2",owner);
        if(rows.isEmpty()) return local("I couldn't find a matching claim in your account. Open My claims to check the reference.",null,null);
        if(rows.size()>1) return local("Which claim should I check? Provide its claim UUID from My claims.",null,null);
        return local("Current status: "+rows.getFirst().get("status").toString().replace('_',' ')+".",null,null);
    }

    private static Topic topic(String q) {
        if(q.contains("remaining") || q.contains("balance")) return Topic.BALANCE;
        if(q.contains("reimburs") || q.contains("pay out") || q.contains("payout") || q.contains("how much would")
            || MONEY.matcher(q).find()) return Topic.ESTIMATE;
        if(q.contains("documen") || q.contains("paperwork")) return Topic.DOCUMENTS;
        if(q.contains("deductible")) return Topic.DEDUCTIBLE;
        if(q.contains("waiting period") || q.contains("waiting time")) return Topic.WAITING;
        if(q.contains("exclusion") || q.contains("excluded")) return Topic.EXCLUSION;
        if(q.contains("premium")) return Topic.PREMIUM;
        if(q.contains("coverage limit") || q.contains("maximum coverage") || q.contains("maximum cover") || q.contains("how much coverage")) return Topic.LIMIT;
        if(q.contains("cover") || q.contains("cosmetic surg")) return Topic.COVERAGE;
        return Topic.UNKNOWN;
    }

    private static boolean mentions(String q,String term) {
        return Pattern.compile("(?<![a-z0-9])"+Pattern.quote(term.toLowerCase(Locale.ROOT))+"(?![a-z0-9])").matcher(q).find();
    }

    private static String money(BigDecimal amount) {
        return "₹"+String.format(Locale.ROOT,"%,.2f",amount).replaceFirst("\\.00$","");
    }

    private static String cite(String answer,Passage source) {
        return answer+" ["+source.source()+", p. "+source.page()+"]";
    }

    private static Result local(String answer,Passage source,UUID context) {
        return new Result(source==null?answer:cite(answer,source),source==null?List.of():List.of(source),context,"RETRIEVAL_ONLY");
    }

    private static Result unsupported() {
        return local("I couldn't find a relevant policy answer. Ask about a plan's coverage limit, documents, deductible, or exclusions.",null,null);
    }

    @GetMapping("/sessions") List<Map<String,Object>> sessions(@AuthenticationPrincipal Jwt jwt) {
        allow(jwt,"CUSTOMER");
        return db.queryForList("select id,title,created_at from chat_sessions where user_id=? order by created_at desc limit 50",actor(jwt));
    }
    @GetMapping("/sessions/{id}") List<Map<String,Object>> messages(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        allow(jwt,"CUSTOMER");
        owned(jwt,id);
        return db.queryForList("select speaker,content,created_at from chat_messages where session_id=? order by id",id);
    }
    private void owned(Jwt jwt,UUID id) { one(db,"select id from chat_sessions where id=? and user_id=?",id,actor(jwt)); }

    static List<Passage> retrieve(String question,List<Passage> corpus,int count) {
        var query=words(question);
        var ranked=new ArrayList<Map.Entry<Passage,Integer>>();
        for(Passage passage:corpus) {
            var section=words(passage.section());
            var terms=words(passage.source()+" "+passage.text());
            int score=query.stream().mapToInt(word->(section.contains(word)?3:0)+(terms.contains(word)?1:0)).sum();
            long matches=query.stream().filter(word->section.contains(word)||terms.contains(word)).count();
            if(score>0 && matches>=Math.min(query.size(),2)) ranked.add(Map.entry(passage,score));
        }
        ranked.sort(Map.Entry.<Passage,Integer>comparingByValue().reversed());
        if(ranked.isEmpty()) return List.of();
        int floor=Math.max(1,ranked.getFirst().getValue()-2);
        return ranked.stream().filter(entry->entry.getValue()>=floor).limit(count).map(Map.Entry::getKey).toList();
    }

    static Set<String> words(String value) {
        var result=new HashSet<String>();
        for(String word:Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if(word.length()>=3 && !STOP.contains(word)) result.add(word.length()>4&&word.endsWith("s")?word.substring(0,word.length()-1):word);
        }
        return result;
    }
}
