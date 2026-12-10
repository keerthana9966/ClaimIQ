package com.claimiq;

import static com.claimiq.Support.*;
import static org.springframework.http.HttpStatus.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/knowledge/documents")
class Knowledge {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final boolean vector;
    private final String base;
    private final String key;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    Knowledge(JdbcTemplate db,ObjectMapper json,@Value("${KNOWLEDGE_VECTOR:false}") boolean vector,
              @Value("${claimiq.ai-url}") String base,@Value("${claimiq.ai-key}") String key) {
        this.db=db; this.json=json; this.vector=vector; this.base=base; this.key=key;
    }

    @GetMapping List<Map<String,Object>> list(@AuthenticationPrincipal Jwt jwt) {
        allow(jwt,"ADMIN");
        return db.queryForList("select * from knowledge_documents order by created_at desc limit 100");
    }

    @PostMapping @Transactional @ResponseStatus(CREATED)
    Map<String,Object> ingest(@AuthenticationPrincipal Jwt jwt,@RequestParam String title,@RequestParam MultipartFile file,
                              @RequestParam(required=false) UUID ownerId) throws IOException,InterruptedException {
        allow(jwt,"ADMIN");
        require(!title.isBlank() && title.length()<=180,BAD_REQUEST,"Enter a title up to 180 characters");
        if(ownerId!=null) one(db,"select id from users where id=? and role='CUSTOMER'",ownerId);
        require("application/pdf".equals(file.getContentType()),UNSUPPORTED_MEDIA_TYPE,"Upload a text-bearing PDF");
        var request=HttpRequest.newBuilder(URI.create(base+"/pdf-pages")).timeout(Duration.ofSeconds(17))
            .header("X-Service-Key",key).header("Content-Type","application/pdf")
            .POST(HttpRequest.BodyPublishers.ofByteArray(file.getBytes())).build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofString());
        require(response.statusCode()!=422,UNPROCESSABLE_ENTITY,"No readable PDF text was found");
        require(response.statusCode()==200,SERVICE_UNAVAILABLE,"PDF text extraction unavailable");
        var pages=json.readTree(response.body()).path("pages");
        require(pages.isArray() && !pages.isEmpty(),UNPROCESSABLE_ENTITY,"The PDF contains no readable text");
        UUID id=UUID.randomUUID();
        db.update("insert into knowledge_documents(id,owner_id,created_by,title) values (?,?,?,?)",id,ownerId,actor(jwt),title.strip());
        int chunks=0;
        for(var page:pages) {
            String text=page.path("text").asText().replaceAll("\\s+"," ");
            for(int start=0;start<text.length();) {
                int stop=Math.min(text.length(),start+850);
                if(stop<text.length()) {
                    int boundary=text.lastIndexOf(' ',stop);
                    if(boundary>start+600) stop=boundary;
                }
                String content=text.substring(start,stop).strip();
                if(vector) db.update("insert into document_chunks(document_id,page,content,embedding) values (?,?,?,cast(? as vector))",
                    id,page.path("page").asInt(),content,embedding(content));
                else db.update("insert into document_chunks(document_id,page,content) values (?,?,?)",
                    id,page.path("page").asInt(),content);
                chunks++;
                if(stop==text.length()) break;
                start=stop-95;
            }
        }
        audit(db,jwt,"KNOWLEDGE_INGESTED",id,"Indexed "+chunks+" passages");
        return Map.of("id",id,"chunks",chunks);
    }

    List<Assistant.Passage> candidates(UUID owner) {
        String visible="""
            select d.title,c.page,c.content from document_chunks c
            join knowledge_documents d on d.id=c.document_id where (d.owner_id is null or d.owner_id=?)
            """;
        return passages(db.queryForList(visible+" order by c.id desc limit 1000",owner));
    }

    List<Assistant.Passage> semanticCandidates(UUID owner,String question) {
        if(!vector || Assistant.words(question).size()<2) return List.of();
        return passages(db.queryForList("""
            with visible as materialized (
                select d.title,c.page,c.content,c.embedding from document_chunks c
                join knowledge_documents d on d.id=c.document_id
                where (d.owner_id is null or d.owner_id=?) and c.embedding is not null
            ), ranked as (
                select title,page,content,embedding <=> cast(? as vector) distance from visible
            )
            select title,page,content from ranked where distance <= 0.48 order by distance limit 3
            """,owner,embedding(question)));
    }

    private List<Assistant.Passage> passages(List<Map<String,Object>> rows) {
        return rows.stream().map(row->new Assistant.Passage(row.get("title").toString(),
            ((Number)row.get("page")).intValue(),"uploaded policy document",row.get("content").toString())).toList();
    }

    static String embedding(String text) {
        int[] vector=new int[128];
        for(String word:Assistant.words(text)) {
            String term=switch(word) {
                case "expense","cost","charge" -> "amount";
                case "invoice","receipt","bill" -> "evidence";
                case "hospital","medical","health" -> "health";
                case "vehicle","motor","car" -> "motor";
                default -> word;
            };
            int index=Math.floorMod(term.hashCode(),vector.length);
            vector[index]++;
        }
        return Arrays.toString(vector);
    }
}
