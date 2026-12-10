package com.claimiq;

import static com.claimiq.Support.*;
import java.time.*;
import java.util.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final JdbcTemplate db;
    private final BCryptPasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final boolean secure;
    private final String dummyHash;
    private final AuthRateLimit rateLimit;

    AuthController(JdbcTemplate db, BCryptPasswordEncoder passwords, JwtEncoder encoder, AuthRateLimit rateLimit,
                   @Value("${claimiq.secure-cookie}") boolean secure) {
        this.db = db;
        this.passwords = passwords;
        this.encoder = encoder;
        this.secure = secure;
        this.rateLimit = rateLimit;
        this.dummyHash = passwords.encode(SecurityConfig.randomToken());
    }

    record Registration(@NotBlank @Size(max=100) String name, @NotBlank @Email @Size(max=254) String email,
                        @NotBlank @Size(min=12,max=72) String password) {}
    record Login(@NotBlank @Email @Size(max=254) String email, @NotBlank @Size(max=72) String password) {}

    @GetMapping("/csrf") Map<String,String> csrf(CsrfToken token) { return Map.of("token",token.getToken()); }

    @PostMapping("/register") @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> register(@Valid @RequestBody Registration request, HttpServletRequest http) {
        limit(http);
        require(request.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72,
            HttpStatus.BAD_REQUEST,"Password must fit within 72 UTF-8 bytes");
        UUID id = UUID.randomUUID();
        try {
            db.update("insert into users values (?,?,?,?,?)",id,email(request.email()),request.name().trim(),
                passwords.encode(request.password()),"CUSTOMER");
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT,"Email already registered");
        }
        return Map.of("id",id);
    }

    @PostMapping("/login") @Transactional
    Map<String,Object> login(@Valid @RequestBody Login request, HttpServletRequest http, HttpServletResponse response) {
        limit(http);
        var matches = db.queryForList("select * from users where email=?",email(request.email()));
        var user = matches.isEmpty() ? Map.<String,Object>of() : matches.getFirst();
        boolean valid = request.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=72
            && passwords.matches(request.password(), (String) user.getOrDefault("password_hash",dummyHash));
        require(valid && !matches.isEmpty(),HttpStatus.UNAUTHORIZED,"Invalid email or password");
        return issue(user,response);
    }

    @PostMapping("/refresh") @Transactional
    Map<String,Object> refresh(@CookieValue(name="claimiq_refresh",required=false) String token,
                               HttpServletRequest http, HttpServletResponse response) {
        require(token != null,HttpStatus.UNAUTHORIZED,"Refresh session expired");
        require(rateLimit.allow(http.getRemoteAddr(),true),HttpStatus.TOO_MANY_REQUESTS,"Too many refresh requests");
        String hash = digest(token);
        var matches = db.queryForList("select u.* from users u join refresh_tokens t on t.user_id=u.id where t.digest=? and t.expires_at>current_timestamp",hash);
        require(!matches.isEmpty() && db.update("delete from refresh_tokens where digest=?",hash)==1,
            HttpStatus.UNAUTHORIZED,"Refresh session expired");
        return issue(matches.getFirst(),response);
    }

    @PostMapping("/logout") @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@CookieValue(name="claimiq_refresh",required=false) String token, HttpServletResponse response) {
        if (token != null) db.update("delete from refresh_tokens where digest=?",digest(token));
        cookie(response,"",0);
    }

    @GetMapping("/me") Map<String,Object> me(@AuthenticationPrincipal Jwt jwt) {
        return one(db,"select id,email,name,role from users where id=?",actor(jwt));
    }

    @PatchMapping("/me") Map<String,Object> profile(@AuthenticationPrincipal Jwt jwt, @RequestBody Map<String,String> body) {
        String name = body.getOrDefault("name","").strip();
        require(!name.isEmpty() && name.length()<=100,HttpStatus.BAD_REQUEST,"Enter a name up to 100 characters");
        db.update("update users set name=? where id=?",name,actor(jwt));
        return me(jwt);
    }

    private Map<String,Object> issue(Map<String,Object> user, HttpServletResponse response) {
        UUID id = (UUID) user.get("id");
        String role = user.get("role").toString();
        String refresh = SecurityConfig.randomToken();
        db.update("insert into refresh_tokens values (?,?,?)",digest(refresh),id,OffsetDateTime.now(ZoneOffset.UTC).plusDays(7));
        cookie(response,refresh,604800);
        return Map.of("accessToken",SecurityConfig.token(encoder,id,role),"id",id,"role",role,"name",user.get("name"));
    }

    private void cookie(HttpServletResponse response,String value,int age) {
        response.addHeader("Set-Cookie",ResponseCookie.from("claimiq_refresh",value).httpOnly(true).secure(secure)
            .sameSite("Strict").path("/api/v1/auth").maxAge(age).build().toString());
    }

    private void limit(HttpServletRequest request) {
        require(rateLimit.allow(request.getRemoteAddr(),false),HttpStatus.TOO_MANY_REQUESTS,"Too many authentication requests");
    }

    private String email(String value) { return value.strip().toLowerCase(Locale.ROOT); }

    @Bean ApplicationRunner demo(@Value("${claimiq.demo-password}") String password,
                                 @Value("${spring.profiles.active:}") String profiles) {
        return args -> {
            if (password.isBlank() || Arrays.asList(profiles.split(",")).contains("prod")) return;
            require(password.length()>=12,HttpStatus.BAD_REQUEST,"Demo password must contain at least 12 characters");
            for (String role : List.of("CUSTOMER","CLAIMS_OFFICER","FRAUD_ANALYST","ADMIN")) {
                String address = role.toLowerCase(Locale.ROOT)+"@claimiq.test";
                if (db.queryForList("select id from users where email=?",address).isEmpty())
                    db.update("insert into users values (?,?,?,?,?)",UUID.randomUUID(),address,role.replace('_',' '),passwords.encode(password),role);
            }
        };
    }
}
