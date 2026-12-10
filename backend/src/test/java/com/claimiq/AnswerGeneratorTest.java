package com.claimiq;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AnswerGeneratorTest {
    @Test void disabledProviderNeverSends() {
        var client=mock(HttpClient.class);
        var generator=new AnswerGenerator(new ObjectMapper(),"","","",client);
        assertThat(generator.generate("LIMIT","Public fact",List.of("Approved sentence."))).isEmpty();
        verifyNoInteractions(client);
    }

    @Test @SuppressWarnings("unchecked") void rejectsInvalidCitationAndInventedAnswerAndHandlesOutage() throws Exception {
        var json=new ObjectMapper();
        var client=mock(HttpClient.class);
        HttpResponse<String> response=mock(HttpResponse.class);
        when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(response);
        var generator=new AnswerGenerator(json,"https://provider.example/compatible","fixture","fixture",client);
        when(response.statusCode()).thenReturn(200);
        for(var item:List.of(Map.of("answer","Public answer.","citation","S2"),
                Map.of("answer","Invented.","citation","S1"),Map.of("answer","Public answer.","citation","S1"))) {
            String content=json.writeValueAsString(item);
            when(response.body()).thenReturn(json.writeValueAsString(Map.of("choices",List.of(Map.of("message",Map.of("content",content))))));
            assertThat(generator.generate("LIMIT","Public fact",List.of("Public answer.")).isPresent())
                .isEqualTo(item.get("answer").equals("Public answer.") && item.get("citation").equals("S1"));
        }
        when(response.statusCode()).thenReturn(503);
        assertThat(generator.generate("LIMIT","Public fact",List.of("Public answer."))).isEmpty();
    }
}
