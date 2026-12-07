package io.github.chenyouxin8.chenaiagent.task;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Service
public class RequestIdentityService {

    private static final String TENANT_HEADER = "X-Tenant-Id";
    private static final String USER_HEADER = "X-User-Id";
    private static final String ADMIN_TOKEN_HEADER = "X-Admin-Token";
    private static final String IDENTITY_TOKEN_HEADER = "X-Identity-Token";

    private final boolean trustIdentityHeaders;
    private final boolean requireIdentityHeaders;
    private final boolean oauth2Enabled;
    private final String legacyAdminToken;
    private final String legacyIdentityToken;
    private final String legacyTenantId;
    private final String legacyUserId;

    @Autowired
    public RequestIdentityService(
            @Value("${chenmanus.security.trust-identity-headers:false}") boolean trustIdentityHeaders,
            @Value("${chenmanus.security.require-identity-headers:false}") boolean requireIdentityHeaders,
            @Value("${chenmanus.security.mode:legacy}") String securityMode,
            @Value("${chenmanus.security.legacy-admin-token:}") String legacyAdminToken,
            @Value("${chenmanus.security.legacy-identity-token:}") String legacyIdentityToken,
            @Value("${chenmanus.security.legacy-tenant-id:default}") String legacyTenantId,
            @Value("${chenmanus.security.legacy-user-id:local}") String legacyUserId
    ) {
        this.trustIdentityHeaders = trustIdentityHeaders;
        this.requireIdentityHeaders = requireIdentityHeaders;
        this.oauth2Enabled = "oauth2".equalsIgnoreCase(securityMode);
        this.legacyAdminToken = normalizeConfig(legacyAdminToken, "");
        this.legacyIdentityToken = normalizeConfig(legacyIdentityToken, "");
        this.legacyTenantId = normalizeConfig(legacyTenantId, "default");
        this.legacyUserId = normalizeConfig(legacyUserId, "local");
    }

    /**
     * 兼容测试与手动构造：不配置 legacy 身份令牌时保持原有宽松行为。
     * Spring 注入走上面的全参数构造器。
     */
    public RequestIdentityService(boolean trustIdentityHeaders, boolean requireIdentityHeaders,
                                  String securityMode, String legacyAdminToken) {
        this(trustIdentityHeaders, requireIdentityHeaders, securityMode, legacyAdminToken, "", "default", "local");
    }

    /**
     * 校验当前请求身份。
     *
     * <p>oauth2 模式要求 SecurityContext 中已有已认证主体；legacy 模式在配置了身份令牌后
     * 强制校验 {@value #IDENTITY_TOKEN_HEADER}，未配置时保持本机单用户兼容（不额外拦截）。
     */
    public void requireIdentity(HttpServletRequest request) {
        if (oauth2Enabled) {
            authenticated();
            return;
        }
        assertLegacyIdentity(request);
    }

    public String tenantId(HttpServletRequest request, String candidate) {
        if (oauth2Enabled) return requiredJwtClaim("tenant_id", "tenant");
        if (legacyIdentityEnforced()) {
            assertLegacyIdentity(request);
            return legacyTenantId;
        }
        return resolve(request, TENANT_HEADER, candidate, "default");
    }

    public String userId(HttpServletRequest request, String candidate) {
        if (oauth2Enabled) return normalize(authenticated().getName(), "anonymous");
        if (legacyIdentityEnforced()) {
            assertLegacyIdentity(request);
            return legacyUserId;
        }
        return resolve(request, USER_HEADER, candidate, "anonymous");
    }

    public boolean isAdmin(HttpServletRequest request) {
        if (!oauth2Enabled) return false;
        return authenticated().getAuthorities().stream()
                .anyMatch(authority -> "ROLE_TENANT_ADMIN".equalsIgnoreCase(authority.getAuthority())
                        || "ROLE_PLATFORM_ADMIN".equalsIgnoreCase(authority.getAuthority()));
    }

    // legacy 模式的审批门禁：
    // - 配置了身份令牌时，审批请求必须携带正确令牌，且身份被绑定为部署侧租户/用户，
    //   后续 TaskScopeService 只允许审批自己名下的任务，不能再冒领他人身份；
    // - 未配置身份令牌但配置了管理令牌时，审批退化为「需管理员令牌」，与 X-Admin-Token 门禁一致；
    // - 两者都未配置时保持本机单用户兼容（仅回环部署）。
    public boolean canApprove(HttpServletRequest request) {
        if (oauth2Enabled) return isAdmin(request);
        if (legacyIdentityEnforced()) {
            return hasLegacyIdentity(request);
        }
        if (!legacyAdminToken.isEmpty()) {
            return hasLegacyAdminToken(request);
        }
        return true;
    }

    // 管理接口（DLQ 重放、租户配额）门禁：oauth2 模式由 SecurityFilterChain 的管理员角色规则把守；
    // legacy 模式无鉴权，必须配置令牌后凭 X-Admin-Token 访问，未配置令牌时直接拒绝（fail-closed）
    public void requireAdminAccess(HttpServletRequest request) {
        if (oauth2Enabled) return;
        if (legacyAdminToken.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "legacy 模式下管理接口默认关闭：配置 CHENMANUS_LEGACY_ADMIN_TOKEN 后凭请求头 X-Admin-Token 访问");
        }
        if (!hasLegacyAdminToken(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "管理令牌缺失或不正确");
        }
    }

    // 审计 actor 来源标记：oauth2 模式取自已验证的 JWT subject；legacy 模式（未配置身份令牌时）
    // 身份仍由调用方自述，加 legacy: 前缀使审计记录不冒充已认证身份
    public String auditActor(HttpServletRequest request, String candidate) {
        String actor = userId(request, candidate);
        return oauth2Enabled ? actor : "legacy:" + actor;
    }

    public boolean isPlatformAdmin(HttpServletRequest request) {
        if (!oauth2Enabled) return false;
        return authenticated().getAuthorities().stream()
                .anyMatch(authority -> "ROLE_PLATFORM_ADMIN".equalsIgnoreCase(authority.getAuthority()));
    }

    private boolean legacyIdentityEnforced() {
        return !oauth2Enabled && !legacyIdentityToken.isEmpty();
    }

    /**
     * legacy 身份令牌校验：配置令牌后，请求必须携带与配置完全一致的 {@value #IDENTITY_TOKEN_HEADER}。
     * 使用常量时间比较，避免按字节比较泄露令牌前缀。
     */
    private void assertLegacyIdentity(HttpServletRequest request) {
        if (!legacyIdentityEnforced()) return;
        if (!hasLegacyIdentity(request)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "legacy 模式需要正确的身份令牌：" + IDENTITY_TOKEN_HEADER);
        }
    }

    private boolean hasLegacyIdentity(HttpServletRequest request) {
        if (!legacyIdentityEnforced()) return true;
        String provided = request == null ? null : request.getHeader(IDENTITY_TOKEN_HEADER);
        return provided != null && !provided.isBlank() && MessageDigest.isEqual(
                legacyIdentityToken.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8));
    }

    private boolean hasLegacyAdminToken(HttpServletRequest request) {
        String provided = request == null ? null : request.getHeader(ADMIN_TOKEN_HEADER);
        return provided != null && MessageDigest.isEqual(
                legacyAdminToken.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8));
    }

    private static String normalizeConfig(String value, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        return value.trim();
    }

    private String resolve(HttpServletRequest request, String header, String candidate, String fallback) {
        String headerValue = request == null ? null : request.getHeader(header);
        if (trustIdentityHeaders) {
            if (headerValue == null || headerValue.isBlank()) {
                if (requireIdentityHeaders) {
                    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少可信身份头：" + header);
                }
            } else {
                return normalize(headerValue, fallback);
            }
        }
        return normalize(candidate, fallback);
    }

    private String requiredJwtClaim(String primary, String secondary) {
        Authentication authentication = authenticated();
        Object principal = authentication.getPrincipal();
        if (!(principal instanceof Jwt jwt)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "OAuth2 身份不是有效 JWT");
        }
        Object value = jwt.getClaim(primary);
        if (value == null || String.valueOf(value).isBlank()) value = jwt.getClaim(secondary);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "JWT 缺少租户标识 claim：" + primary);
        }
        return normalize(String.valueOf(value), null);
    }

    private Authentication authenticated() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少有效登录身份");
        }
        return authentication;
    }

    private String normalize(String value, String fallback) {
        if (value == null || value.isBlank()) {
            if (fallback == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "身份标识不能为空");
            return fallback;
        }
        String normalized = value.trim();
        return normalized.substring(0, Math.min(128, normalized.length()));
    }
}
