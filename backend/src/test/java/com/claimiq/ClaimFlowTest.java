package com.claimiq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties={
    "spring.datasource.url=jdbc:h2:mem:integration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "claimiq.jwt-secret=test-fixture-signing-key-00000000000000",
    "claimiq.secure-cookie=false","claimiq.documents=target/claim-test-evidence"
})
@AutoConfigureMockMvc
class ClaimFlowTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired BCryptPasswordEncoder passwords;
    @org.springframework.test.context.bean.override.mockito.MockitoBean AnswerGenerator generator;

    private UUID account(String role) {
        UUID id=UUID.randomUUID();
        db.update("insert into users values (?,?,?,?,?)",id,id+"@example.test","Synthetic Account",passwords.encode("SyntheticAccount42"),role);
        return id;
    }

    private JwtRequestPostProcessor auth(UUID account,String role) {
        return jwt().jwt(jwt->jwt.subject(account.toString()).claim("role",role))
            .authorities(new SimpleGrantedAuthority("ROLE_"+role));
    }

    private String createPolicy(UUID customer) throws Exception {
        var result=mvc.perform(post("/api/v1/policies").with(auth(customer,"CUSTOMER")).contentType("application/json")
            .content("{\"productId\":\"10000000-0000-0000-0000-000000000001\"}"))
            .andExpect(status().isCreated()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    @Test void settlementDeductsCoverageOnceAndProtectsOwnership() throws Exception {
        UUID customer=account("CUSTOMER");
        UUID alternate=account("CUSTOMER");
        UUID officer=account("CLAIMS_OFFICER");
        String policy=createPolicy(customer);
        var result=mvc.perform(post("/api/v1/claims").with(auth(customer,"CUSTOMER")).contentType("application/json")
            .content("""
                {"policyId":"%s","incidentOn":"%s","amount":12000,"description":"Synthetic hospital invoice"}
                """.formatted(policy,LocalDate.now(ZoneOffset.UTC))))
            .andExpect(status().isCreated()).andReturn();
        String claim=json.readTree(result.getResponse().getContentAsString()).get("id").asText();
        String route="/api/v1/claims/"+claim;
        mvc.perform(get(route).with(auth(alternate,"CUSTOMER"))).andExpect(status().isNotFound());
        mvc.perform(post(route+"/submit").with(auth(customer,"CUSTOMER"))).andExpect(status().isOk());
        mvc.perform(post(route+"/submit").with(auth(customer,"CUSTOMER"))).andExpect(status().isConflict());
        UUID claimId=UUID.fromString(claim);
        // Position the claim after processing to test officer decisions and transactional settlement.
        db.update("delete from processing_jobs where claim_id=?",claimId);
        db.update("update claims set status='UNDER_REVIEW',officer_id=? where id=?",officer,claimId);
        mvc.perform(get(route+"/eligibility").with(auth(officer,"CLAIMS_OFFICER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.rule_id=='REQUIRED_DOCUMENT')].passed").value(org.hamcrest.Matchers.contains(false)));
        mvc.perform(post(route+"/decision").with(auth(officer,"CLAIMS_OFFICER")).contentType("application/json")
            .content("{\"status\":\"APPROVED\",\"amount\":12000,\"reason\":\"Invalid deductible\"}"))
            .andExpect(status().isBadRequest());
        mvc.perform(post(route+"/decision").with(auth(officer,"CLAIMS_OFFICER")).contentType("application/json")
            .content("{\"status\":\"APPROVED\",\"amount\":11000,\"reason\":\"Invoice verified\"}"))
            .andExpect(status().isOk());
        mvc.perform(post(route+"/settle").with(auth(officer,"CLAIMS_OFFICER"))).andExpect(status().isOk());
        mvc.perform(post(route+"/settle").with(auth(officer,"CLAIMS_OFFICER"))).andExpect(status().isConflict());
        mvc.perform(get("/api/v1/policies/"+policy).with(auth(customer,"CUSTOMER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.remaining").value(489000));
        assertThat(db.queryForObject("select count(*) from audit_logs where resource_id=? and detail like '%SETTLED'",Integer.class,claimId)).isEqualTo(1);
    }

    @Test void authRequiresCsrfAndRotatesRefreshToken() throws Exception {
        UUID account=account("CUSTOMER");
        String login="{\"email\":\""+account+"@example.test\",\"password\":\"SyntheticAccount42\"}";
        mvc.perform(post("/api/v1/auth/login").contentType("application/json").content(login)).andExpect(status().isForbidden());
        var response=mvc.perform(post("/api/v1/auth/login").with(csrf().asHeader()).contentType("application/json").content(login))
            .andExpect(status().isOk()).andReturn().getResponse();
        String token=json.readTree(response.getContentAsString()).get("accessToken").asText();
        var cookie=response.getCookie("claimiq_refresh");
        assertThat(cookie).isNotNull();
        mvc.perform(post("/api/v1/auth/refresh").with(csrf().asHeader()).cookie(cookie)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/refresh").with(csrf().asHeader()).cookie(cookie)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization","Bearer "+token)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/admin/users").header("Authorization","Bearer "+token)).andExpect(status().isForbidden());
        db.update("update users set role='ADMIN' where id=?",account);
        mvc.perform(get("/api/v1/auth/me").header("Authorization","Bearer "+token)).andExpect(status().isUnauthorized());
    }

    @Test void assistantDoesNotExposeAnotherAccountsConversation() throws Exception {
        UUID owner=account("CUSTOMER");
        UUID alternate=account("CUSTOMER");
        var reply=mvc.perform(post("/api/v1/assistant/chat").with(auth(owner,"CUSTOMER")).contentType("application/json")
            .content("{\"question\":\"Which documents are required for motor insurance?\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("Repair invoice"))).andReturn();
        String session=json.readTree(reply.getResponse().getContentAsString()).get("sessionId").asText();
        mvc.perform(get("/api/v1/assistant/sessions/"+session).with(auth(alternate,"CUSTOMER"))).andExpect(status().isNotFound());
    }

    @Test void contextualEstimateIsExactAndSessionIsOwnerScoped() throws Exception {
        UUID owner=account("CUSTOMER");
        UUID alternate=account("CUSTOMER");
        var reply=mvc.perform(post("/api/v1/assistant/chat").with(auth(owner,"CUSTOMER"))
            .contentType("application/json").content(json.writeValueAsString(java.util.Map.of("question","What is the maximum coverage under Health Essential?"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sources[0].page").value(1)).andReturn();
        String session=json.readTree(reply.getResponse().getContentAsString()).get("sessionId").asText();
        String followup=json.writeValueAsString(java.util.Map.of("sessionId",session,
            "question","Calculate reimbursement for an eligible claim of ₹25,000."));
        mvc.perform(post("/api/v1/assistant/chat").with(auth(alternate,"CUSTOMER"))
            .contentType("application/json").content(followup)).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/assistant/chat").with(auth(owner,"CUSTOMER"))
            .contentType("application/json").content(followup)).andExpect(status().isOk())
            .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("₹24,000")))
            .andExpect(jsonPath("$.mode").value("RETRIEVAL_ONLY"));
    }


    @Test void providerGetsOnlyCatalogFactsAfterOptInAndFallsBackOnFailure() throws Exception {
        UUID owner=account("CUSTOMER");
        var question="What is the maximum coverage under Health Essential? Case reference personal-note-abc.";
        var endpoint="/api/v1/assistant/chat";
        mvc.perform(post(endpoint).with(auth(owner,"CUSTOMER")).contentType("application/json")
            .content(json.writeValueAsString(java.util.Map.of("question",question,"useProvider",false))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("RETRIEVAL_ONLY"));
        org.mockito.Mockito.verifyNoInteractions(generator);
        org.mockito.Mockito.when(generator.configured()).thenReturn(true);
        String canonical="The maximum coverage under Health Essential is ₹500,000.";
        String alternate="Health Essential has a coverage limit of ₹500,000.";
        org.mockito.Mockito.when(generator.generate("LIMIT",canonical,java.util.List.of(canonical,alternate)))
            .thenReturn(java.util.Optional.empty(),java.util.Optional.of(new AnswerGenerator.GroundedAnswer(alternate,"S1")));
        String body=json.writeValueAsString(java.util.Map.of("question",question,"useProvider",true));
        mvc.perform(post(endpoint).with(auth(owner,"CUSTOMER")).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("RETRIEVAL_ONLY"))
            .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("temporarily unavailable")));
        mvc.perform(post(endpoint).with(auth(owner,"CUSTOMER")).contentType("application/json").content(body))
            .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("PROVIDER_ASSISTED"))
            .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString(alternate)));
        org.mockito.Mockito.verify(generator,org.mockito.Mockito.times(2))
            .generate("LIMIT",canonical,java.util.List.of(canonical,alternate));
    }

    @Test void estimatesUseOwnRemainingCoverageAndHideForeignPolicyReferences() throws Exception {
        UUID owner=account("CUSTOMER");
        UUID alternate=account("CUSTOMER");
        String policy=createPolicy(owner);
        db.update("update insurance_policies set remaining=12000 where id=?",UUID.fromString(policy));
        String endpoint="/api/v1/assistant/chat";
        String estimate=json.writeValueAsString(java.util.Map.of("question",
            "Calculate reimbursement for an eligible claim of ₹25,000 on policy "+policy));
        mvc.perform(post(endpoint).with(auth(owner,"CUSTOMER")).contentType("application/json").content(estimate))
            .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("₹12,000")));
        mvc.perform(post(endpoint).with(auth(alternate,"CUSTOMER")).contentType("application/json").content(estimate))
            .andExpect(status().isOk()).andExpect(jsonPath("$.sources.length()").value(0))
            .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("couldn't find that policy")));
        String balance=json.writeValueAsString(java.util.Map.of("question","What is my remaining coverage?"));
        mvc.perform(post(endpoint).with(auth(owner,"CUSTOMER")).contentType("application/json").content(balance))
            .andExpect(status().isOk()).andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.containsString("₹12,000")));
    }

}
