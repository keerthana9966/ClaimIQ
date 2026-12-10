package com.claimiq;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class AnswerGenerator {
    private static final System.Logger LOG=System.getLogger(AnswerGenerator.class.getName());
    private final ObjectMapper json;
    private final HttpClient client;
    private final URI endpoint;
    private final String key;
    private final String model;

    @Autowired
    AnswerGenerator(ObjectMapper json,@Value("${LLM_URL:}") String endpoint,
                    @Value("${LLM_API_KEY:}") String key,@Value("${LLM_MODEL:}") String model) {
        this(json,endpoint,key,model,HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
    }

    AnswerGenerator(ObjectMapper json,String endpoint,String key,String model,HttpClient client) {
        this.json=json;
        this.client=client;
        this.key=key.strip();
        this.model=model.strip();
        this.endpoint=endpoint.isBlank()?null:URI.create(endpoint.strip());
        if(this.endpoint!=null && (!"https".equals(this.endpoint.getScheme()) || this.endpoint.getHost()==null
                || this.endpoint.getUserInfo()!=null || this.endpoint.getFragment()!=null))
            throw new IllegalArgumentException("LLM_URL must be an HTTPS endpoint without embedded credentials");
    }

    boolean configured() { return endpoint!=null && !key.isBlank() && !model.isBlank(); }

    record GroundedAnswer(String answer,String citation) {}

    Optional<GroundedAnswer> generate(String intent, String publicFact, List<String> approvedSentences) {
        if(!configured()) return Optional.empty();
        try {
            String data=json.writeValueAsString(Map.of("intent",intent,"source",Map.of("id","S1","fact",publicFact),
                "validAnswers",approvedSentences));
            var requestBody=Map.of("model",model,"temperature",0,"max_tokens",180,
                "messages",List.of(
                    Map.of("role","system","content","Answer the policy intent using the source. Return only a JSON object with answer and citation. The answer must be one of validAnswers verbatim, and citation must be the source ID."),
                    Map.of("role","user","content",data)));
            var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(7))
                .header("Content-Type","application/json").header("Authorization","Bearer "+key)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(requestBody))).build();
            var response=client.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) {
                LOG.log(System.Logger.Level.WARNING,"Copilot provider returned HTTP status {0}; local answer used",response.statusCode());
                return Optional.empty();
            }
            if(response.body().length()>16000) return fallback("oversized_response");
            var content=json.readTree(response.body()).path("choices").path(0).path("message").path("content").asText();
            var parsed=json.readTree(content);
            if(parsed==null || !parsed.isObject()) return fallback("invalid_response");
            String answer=parsed.path("answer").asText();
            String citation=parsed.path("citation").asText();
            if(!"S1".equals(citation) || !approvedSentences.contains(answer)) return fallback("ungrounded_response");
            return Optional.of(new GroundedAnswer(answer,citation));
        } catch(InterruptedException error) {
            Thread.currentThread().interrupt();
            return fallback("interrupted");
        } catch(IOException | IllegalArgumentException error) {
            return fallback(error instanceof HttpTimeoutException?"timeout":"transport_or_invalid_json");
        }
    }

    private Optional<GroundedAnswer> fallback(String event) {
        LOG.log(System.Logger.Level.WARNING,"Copilot provider failure ({0}); local answer used",event);
        return Optional.empty();
    }
}
