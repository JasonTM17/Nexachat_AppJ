package com.nexachat.auth.config;


import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.support.AccessTokenValidityCache.Validity;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.config.RequestPaths;
import com.nexachat.user.entity.User;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserRepository;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Parses {@code Authorization: Bearer <jwt>} once per request.
 *
 * <ul>
 *   <li>No Bearer header → the chain continues unauthenticated; the entry point
 *       answers 401 for protected endpoints (permitAll endpoints unaffected).</li>
 *   <li>Valid token → {@link com.nexachat.common.dto.JwtPrincipal} (typed userId)
 *       becomes the Authentication principal — the documented principal choice.</li>
 *   <li>Bad/expired token → no authentication is set and the precise error code is
 *       stashed in {@link #AUTH_ERROR_ATTRIBUTE} so the entry point can report
 *       {@code TOKEN_EXPIRED}/{@code TOKEN_INVALID} instead of a generic 401.</li>
 * </ul>
 *
 * <p><b>Revocation:</b> after a logout, logout-all or password change the user
 * row carries a revocation version and cutoff. Tokens must match the current
 * version and postdate the cutoff. The validity lookup is
 * served from {@link AccessTokenValidityCache} when enabled. A cache miss or
 * a zero cache TTL reads the database projection.
 */
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    public static final String AUTH_ERROR_ATTRIBUTE = "nexachat.authErrorCode";
    public static final String ACCESS_TOKEN_ID_ATTRIBUTE = "nexachat.accessTokenId";
    /** Isolated bot-token API prefix; never authenticated by the human JWT filter. */
    static final String BOT_API_PREFIX = "/api/v1/bot-api";
    public static final String EXPIRED_TOKEN_SUBJECT_ATTRIBUTE = "nexachat.expiredTokenSubject";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String ADMIN_PREFIX = "/api/v1/admin/";

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final AccessTokenValidityCache validityCache;

    public JwtAuthFilter(JwtService jwtService,
                         UserRepository userRepository,
                         AccessTokenValidityCache validityCache) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.validityCache = validityCache;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) {
            return false;
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return path.equals(BOT_API_PREFIX) || path.startsWith(BOT_API_PREFIX + "/");
    }

    @Override
    public void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            try {
                JwtService.AccessTokenClaims claims =
                        jwtService.parseAccessTokenClaims(header.substring(BEARER_PREFIX.length()));
                Validity validity = loadValidity(claims.userId(), isAdminRequest(request));
                if (!validity.present()) {
                    request.setAttribute(AUTH_ERROR_ATTRIBUTE, ApiErrorCode.TOKEN_INVALID);
                } else if (validity.suspended()) {
                    // A suspended account's tokens die regardless of issue time:
                    // suspend also stamps the cutoff, but a token minted in the
                    // same second must still fail closed.
                    request.setAttribute(AUTH_ERROR_ATTRIBUTE, ApiErrorCode.ACCOUNT_SUSPENDED);
                } else if (!validity.acceptsAccessToken(claims.issuedAt(), claims.accessTokenVersion())) {
                    request.setAttribute(AUTH_ERROR_ATTRIBUTE, ApiErrorCode.TOKEN_INVALID);
                } else {
                    if (claims.tokenId() != null && !claims.tokenId().isBlank()) {
                        request.setAttribute(ACCESS_TOKEN_ID_ATTRIBUTE, claims.tokenId());
                    }
                    var authentication = new UsernamePasswordAuthenticationToken(
                            new JwtPrincipal(claims.userId(), claims.issuedAt(), claims.expiresAt(),
                                    claims.accessTokenVersion()),
                            null, authoritiesFor(validity.role()));
                    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            } catch (ExpiredJwtException e) {
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, ApiErrorCode.TOKEN_EXPIRED);
                UUID expiredSubject = expiredSubject(e);
                if (expiredSubject != null) {
                    request.setAttribute(EXPIRED_TOKEN_SUBJECT_ATTRIBUTE, expiredSubject);
                }
            } catch (JwtException | IllegalArgumentException e) {
                request.setAttribute(AUTH_ERROR_ATTRIBUTE, ApiErrorCode.TOKEN_INVALID);
            }
        }
        filterChain.doFilter(request, response);
    }

    /**
     * Resolves the account's revocation facts from the bounded cache when
     * enabled, with a database projection on misses and in zero-TTL mode.
     * Admin routes bypass the cache: staff role demotion, suspension and
     * deletion must take effect on the very next admin request, not after
     * the cache TTL and not only on the node that performed the change.
     */
    private Validity loadValidity(UUID userId, boolean bypassCache) {
        if (bypassCache) {
            return userRepository.findAuthValidityById(userId)
                    .map(found -> toValidity(userId, found))
                    .orElseGet(Validity::missing);
        }
        Optional<Validity> cached = validityCache.get(userId);
        if (cached.isPresent()) {
            return cached.get();
        }
        long generation = validityCache.generation();
        Validity loaded = userRepository.findAuthValidityById(userId)
                .map(found -> toValidity(userId, found))
                .orElseGet(Validity::missing);
        validityCache.putIfGeneration(userId, loaded, generation);
        return loaded;
    }

    /**
     * BOT identities are credential-free, suspended senders outside the human
     * account population. They never qualify for a human JWT principal; the
     * rejection keeps the existing suspension rejection shape so human
     * suspension/deletion rules are unchanged.
     */
    private Validity toValidity(UUID userId, UserAuthValidity found) {
        boolean bot = userRepository.findAccountKindById(userId)
                .filter(kind -> kind == User.AccountKind.BOT)
                .isPresent();
        return new Validity(true, found.tokensValidAfter(),
                found.role() == null ? null : found.role().name(),
                bot || found.suspended(), found.accessTokenVersion());
    }

    private static boolean isAdminRequest(HttpServletRequest request) {
        String path = RequestPaths.normalizedPath(request);
        return path.startsWith(ADMIN_PREFIX) || path.equals("/api/v1/admin");
    }

    /**
     * Maps the stored role to Spring authorities. {@code ROLE_} prefix is the
     * framework convention consumed by {@code hasRole} matchers; a missing or
     * unknown role yields the empty list, which fails closed on every
     * role-gated route.
     */
    private static List<SimpleGrantedAuthority> authoritiesFor(String role) {
        if (role == null) {
            return List.of();
        }
        return List.of(new SimpleGrantedAuthority("ROLE_" + role));
    }

    /** Verified subject of a correctly signed but expired token; null when unusable. */
    private static UUID expiredSubject(ExpiredJwtException exception) {
        try {
            String subject = exception.getClaims() == null ? null : exception.getClaims().getSubject();
            return subject == null ? null : UUID.fromString(subject);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
