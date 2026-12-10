package com.claimiq;

import static com.claimiq.Support.*;
import static org.springframework.http.HttpStatus.*;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.nio.file.NoSuchFileException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/claims/{id}/documents")
class Documents {
    private final JdbcTemplate db;
    private final ClaimsController claims;
    private final EvidenceStore storage;

    Documents(JdbcTemplate db,ClaimsController claims,EvidenceStore storage) {
        this.db=db;
        this.claims=claims;
        this.storage=storage;
    }

    @GetMapping List<Map<String,Object>> list(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        claims.access(jwt,id,false);
        return db.queryForList("select id,name,mime,kind,extraction,reviewed from claim_documents where claim_id=? order by name",id);
    }

    @PostMapping @Transactional @ResponseStatus(CREATED)
    Map<String,Object> upload(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,
                              @RequestParam MultipartFile file,@RequestParam String kind) throws IOException {
        allow(jwt,"CUSTOMER");
        var claim=claims.access(jwt,id,true);
        ClaimsController.checkState(claim,"DRAFT","ADDITIONAL_INFORMATION_REQUIRED");
        require(!kind.isBlank()&&kind.length()<=60,BAD_REQUEST,"Select a document type");
        var data=file.getBytes();
        require(data.length>=8 && data.length<=8*1024*1024,BAD_REQUEST,"File must be within 8 MiB");
        String prefix=HexFormat.of().formatHex(data,0,8);
        String mime=prefix.startsWith("255044462d")?"application/pdf":prefix.startsWith("89504e470d0a1a0a")?"image/png":
            prefix.startsWith("ffd8ff")?"image/jpeg":"";
        require(mime.equals(file.getContentType()),UNSUPPORTED_MEDIA_TYPE,"Upload a PDF, PNG, or JPEG with a matching file signature");
        validateStructure(data,mime);
        String name=Optional.ofNullable(file.getOriginalFilename()).orElse("evidence").replaceAll("[^\\p{L}\\p{N}._ -]","_");
        name=name.substring(0,Math.min(name.length(),200));
        String hash=digest(data);
        require(db.queryForObject("select count(*) from claim_documents where claim_id=?",Integer.class,id)<10,
            BAD_REQUEST,"A claim may contain at most ten documents");
        require(db.queryForObject("select count(*) from claim_documents where claim_id=? and digest=?",Integer.class,id,hash)==0,
            CONFLICT,"This file is already attached");
        UUID document=UUID.randomUUID();
        storage.put(document,data,mime);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if(status!=STATUS_COMMITTED) try { storage.remove(document); } catch(IOException ex) {
                    System.getLogger(Documents.class.getName()).log(System.Logger.Level.WARNING,"Orphaned evidence file "+document);
                }
            }
        });
        db.update("insert into claim_documents(id,claim_id,name,mime,kind,digest) values (?,?,?,?,?,?)",document,id,name,mime,kind,hash);
        audit(db,jwt,"DOCUMENT_UPLOADED",id,document.toString());
        return Map.of("id",document,"name",name,"kind",kind);
    }

    private static void validateStructure(byte[] data,String mime) {
        if("application/pdf".equals(mime)) {
            int tail=Math.max(0,data.length-1024);
            String trailer=new String(data,tail,data.length-tail,java.nio.charset.StandardCharsets.ISO_8859_1);
            require(trailer.stripTrailing().endsWith("%%EOF"),UNPROCESSABLE_ENTITY,"Incomplete PDF");
            return;
        }
        try(var stream=new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers=ImageIO.getImageReaders(stream);
            require(readers.hasNext(),UNPROCESSABLE_ENTITY,"Unreadable image");
            var reader=readers.next();
            try {
                reader.setInput(stream,true,true);
                int width=reader.getWidth(0);
                int height=reader.getHeight(0);
                require(width>0 && height>0 && (long)width*height<=24_000_000,
                    UNPROCESSABLE_ENTITY,"Image exceeds the pixel limit");
                var parameters=reader.getDefaultReadParam();
                int reduction=Math.max(1,(Math.max(width,height)+1599)/1600);
                parameters.setSourceSubsampling(reduction,reduction,0,0);
                reader.read(0,parameters);
            } finally { reader.dispose(); }
        } catch(IOException error) {
            throw new org.springframework.web.server.ResponseStatusException(UNPROCESSABLE_ENTITY,"Unreadable image");
        }
    }

    @GetMapping("/{document}")
    ResponseEntity<byte[]> download(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@PathVariable UUID document) throws IOException {
        claims.access(jwt,id,false);
        var metadata=one(db,"select name from claim_documents where claim_id=? and id=?",id,document);
        byte[] contents;
        try { contents=storage.read(document); }
        catch(NoSuchFileException error) { throw new org.springframework.web.server.ResponseStatusException(NOT_FOUND,"Document unavailable"); }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(metadata.get("name").toString(),java.nio.charset.StandardCharsets.UTF_8).build().toString())
            .cacheControl(CacheControl.noStore()).body(contents);
    }

    @PatchMapping("/{document}") @Transactional
    void verify(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@PathVariable UUID document,
                @RequestBody Map<String,Object> fields) throws com.fasterxml.jackson.core.JsonProcessingException {
        allow(jwt,"ADMIN","CLAIMS_OFFICER");
        claims.access(jwt,id,true);
        var clean=new LinkedHashMap<String,Object>();
        for(String key:List.of("invoice_number","invoice_date","merchant","total","tax","reference")) {
            Object value=fields.get(key);
            if(value!=null) {
                require(value instanceof String && value.toString().length()<=250,BAD_REQUEST,"Invalid extraction field");
                clean.put(key,value);
            }
        }
        require(db.update("update claim_documents set extraction=?,reviewed=true where claim_id=? and id=?",
            new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(clean),id,document)==1,NOT_FOUND,"Document not found");
        audit(db,jwt,"DOCUMENT_REVIEWED",id,document.toString());
    }
}
