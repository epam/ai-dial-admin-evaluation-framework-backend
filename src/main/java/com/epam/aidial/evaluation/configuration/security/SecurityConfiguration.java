package com.epam.aidial.evaluation.configuration.security;

import com.epam.aidial.evaluation.configuration.properties.security.JwtProvidersProperties;
import com.epam.aidial.evaluation.web.security.IssuerToDecoderMapFactory;
import com.epam.aidial.evaluation.web.security.JwtAuthenticationConverterFactory;
import com.epam.aidial.evaluation.web.security.JwtProviderUtils;
import com.epam.aidial.evaluation.web.security.TokenDecoderFactory;
import com.epam.aidial.evaluation.web.security.TokenDecoderFactoryImpl;
import com.epam.aidial.evaluation.web.security.apikey.ApiKeyAuthenticationFilter;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

@Slf4j
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(value = "config.rest.security.mode", havingValue = "oidc", matchIfMissing = true)
@RequiredArgsConstructor
public class SecurityConfiguration {

    private final JwtProvidersProperties jwtProviderProperties;
    private final JwtProviderUtils jwtProviderUtils;

    @Value("${config.rest.security.default.allowedRoles}")
    protected Set<String> defaultAllowedRoles;

    @Value("${config.rest.security.disable-swagger-authorization}")
    protected boolean disableSwaggerAuthorization;

    @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint}")
    protected String mcpEndpoint;

    @Bean
    public Map<String, Set<String>> allowedRolesByIssuer() {
        Map<String, Set<String>> tmpRolesByIssuer = new HashMap<>();
        var providers = jwtProviderProperties.getProviders();
        providers.forEach((name, config) -> {
            Set<String> acceptedRoles = new HashSet<>(defaultAllowedRoles);
            if (config.getAllowedRoles() != null) {
                acceptedRoles.addAll(config.getAllowedRoles());
            }
            var acceptedIssuers = jwtProviderUtils.getAcceptedIssuers(config);
            for (var issuer : acceptedIssuers) {
                tmpRolesByIssuer.put(issuer, acceptedRoles);
            }
        });
        return Map.copyOf(tmpRolesByIssuer);
    }

    @Bean
    public JwtAuthenticationConverterFactory jwtAuthenticationConverterFactory() {
        return new JwtAuthenticationConverterFactory(jwtProviderProperties.getProviders(), jwtProviderUtils);
    }

    @Bean
    public IssuerToDecoderMapFactory issuerToDecoderMapFactory() {
        return new IssuerToDecoderMapFactory(jwtProviderUtils);
    }

    @Bean
    public TokenDecoderFactory tokenDecoderFactory(IssuerToDecoderMapFactory issuerToDecoderMapFactory) {
        return new TokenDecoderFactoryImpl(jwtProviderProperties.getProviders(), issuerToDecoderMapFactory);
    }

    @Bean
    @ConditionalOnBean(ApiKeyAuthenticationFilter.class)
    public FilterRegistrationBean<ApiKeyAuthenticationFilter> apiKeyFilterRegistration(
            ApiKeyAuthenticationFilter filter) {
        // The filter is wired into the Spring Security chain via addFilterBefore() below, not as a
        // top-level servlet filter, so suppress Spring Boot's default auto-registration of it.
        FilterRegistrationBean<ApiKeyAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    /**
     * Lets Prometheus scrape without credentials. {@link EndpointRequest} matches only in the management
     * context, so with a separate {@code management.server.port} the application port stays closed. All
     * other actuator endpoints fall through to {@link #securityFilterChain}, which denies them.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain prometheusSecurityFilterChain(HttpSecurity http) {
        return http.securityMatcher(EndpointRequest.to("prometheus"))
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET)
                        .permitAll()
                        .anyRequest()
                        .denyAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            TokenDecoderFactory tokenDecoderFactory,
            JwtAuthenticationConverterFactory jwtAuthenticationConverterFactory,
            Map<String, Set<String>> allowedRolesByIssuer,
            ObjectProvider<ApiKeyAuthenticationFilter> apiKeyAuthenticationFilter)
            throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(publicPathPatterns())
                        .permitAll()
                        .requestMatchers("/api/v1/**")
                        .authenticated()
                        // Matcher is registered unconditionally (harmless when dial-app-proxy.enabled=false):
                        // only EvalExecuteInternalController actually exposes a path under /api/internal/**,
                        // and that bean is itself @ConditionalOnProperty on dial-app-proxy.enabled, so the path
                        // 404s when the flag is off rather than exposing a live, merely-authenticated endpoint.
                        .requestMatchers("/api/internal/**")
                        .authenticated()
                        .requestMatchers(mcpEndpoint)
                        .authenticated()
                        .anyRequest()
                        .denyAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2ResourceServer(oauth2ResourceServer ->
                        oauth2ResourceServer.jwt(jwt -> jwt.decoder(tokenDecoderFactory.createJwtDecoder())
                                .jwtAuthenticationConverter(token -> {
                                    var issuer = token.getIssuer().toString();
                                    var converter = jwtAuthenticationConverterFactory.getConverter(issuer);
                                    var authenticationToken = converter.convert(token);
                                    var allowedRolesForIssuer = allowedRolesByIssuer.getOrDefault(issuer, Set.of());
                                    var filtered = authenticationToken.getAuthorities().stream()
                                            .map(GrantedAuthority::getAuthority)
                                            .filter(allowedRolesForIssuer::contains)
                                            .map(SimpleGrantedAuthority::new)
                                            .toList();
                                    log.trace(
                                            "Authorization state - token: {}, issuer: {}, authenticationToken: {}, "
                                                    + "allowedRolesForIssuer: {}, authorities: {}",
                                            token,
                                            issuer,
                                            authenticationToken,
                                            allowedRolesForIssuer,
                                            authenticationToken.getAuthorities());
                                    if (filtered.isEmpty()) {
                                        log.warn(
                                                "Access denied for issuer: {}. No allowed roles for user: {}",
                                                issuer,
                                                authenticationToken.getName());
                                        return new JwtAuthenticationToken(token);
                                    }
                                    return new JwtAuthenticationToken(token, filtered, authenticationToken.getName());
                                })));
        apiKeyAuthenticationFilter.ifAvailable(
                filter -> http.addFilterBefore(filter, BearerTokenAuthenticationFilter.class));
        return http.build();
    }

    protected String[] publicPathPatterns() {
        var swaggerPaths =
                disableSwaggerAuthorization ? List.of("/swagger-ui/**", "/v3/api-docs/**") : List.<String>of();
        var unsecuredPaths = List.of("/api/v1/health/**");

        return Stream.of(swaggerPaths, unsecuredPaths)
                .flatMap(Collection::stream)
                .toArray(String[]::new);
    }
}
