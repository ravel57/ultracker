package ru.ravel.ultracker.access.security

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.ClientAuthenticationMethod
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.stereotype.Component
import ru.ravel.ultracker.access.repository.UserRepository
import ru.ravel.ultracker.web.UiWorkspaceStore
import java.net.URI
import java.util.UUID

@Component
class WebOidcLogin(
    private val users: UserRepository,
    private val store: UiWorkspaceStore,
    @Value("\${ultracker.web-oidc.redirect-uri:}") private val redirectUri: String,
    @Value("\${ultracker.web-oidc.client-id:ultracker-web}") private val clientId: String,
    @Value("\${ultracker.web-oidc.token-uri:}") private val tokenUri: String,
    @Value("\${ultracker.web-oidc.subject-bindings:}") subjectBindings: String,
    @Value("\${spring.security.oauth2.resourceserver.jwt.issuer-uri}") issuerUri: String,
    @Value("\${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") jwkSetUri: String
) {
    private val contexts = HttpSessionSecurityContextRepository()
    private val authorizedClients = HttpSessionOAuth2AuthorizedClientRepository()
    private val bindings = subjectBindings.split(',').filter(String::isNotBlank).associate { value ->
        val parts = value.split('=', limit = 2)
        require(parts.size == 2 && parts[0].isNotBlank()) { "Invalid web OIDC subject binding" }
        parts[0].trim() to UUID.fromString(parts[1].trim())
    }
    private val registrationId = "ultracker"
    private val builder = redirectUri.takeIf(String::isNotBlank)?.let { redirect ->
        val uri = URI.create(redirect)
        require(uri.isAbsolute && uri.path == "/login/oauth2/code/$registrationId" && uri.query == null && uri.fragment == null)
        val issuer = issuerUri.trimEnd('/')
        ClientRegistration.withRegistrationId(registrationId)
            .clientId(clientId)
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri(redirect)
            .scope("openid")
            .issuerUri(issuer)
            .authorizationUri("$issuer/protocol/openid-connect/auth")
            .tokenUri(tokenUri.ifBlank { "$issuer/protocol/openid-connect/token" })
            .jwkSetUri(jwkSetUri)
            .userNameAttributeName("sub")
            .clientName("Keycloak")
            .build()
    }

    val enabled: Boolean get() = builder != null

    fun configure(http: HttpSecurity) {
        val registration = builder ?: return
        val oidcUsers = OidcUserService().apply { setRetrieveUserInfo { false } }
        http.oauth2Login { login ->
            login.clientRegistrationRepository(InMemoryClientRegistrationRepository(registration))
                .authorizedClientRepository(authorizedClients)
                .loginPage("/login")
                .userInfoEndpoint { it.oidcUserService(oidcUsers) }
                .successHandler { request, response, original ->
                    authorizedClients.removeAuthorizedClient(registrationId, original, request, response)
                    val external = original.principal as? OidcUser
                    val subject = external?.subject
                    val account = subject?.let { sub ->
                        val bound = bindings[sub]
                        if (bound != null) users.findById(bound).orElse(null) else users.findByOidcSub(sub)
                    }
                    val user = account?.takeIf { it.enabled }?.let { store.getUser(it.id.toString()) }?.takeIf { it.enabled }
                    if (user == null || store.needsInitialSetup()) {
                        reject(request, response, "unlinked")
                    } else {
                        val principal = UltrackerUserPrincipal(user.id, user.handle, "", true)
                        val context = SecurityContextHolder.createEmptyContext()
                        context.authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.authorities)
                        SecurityContextHolder.setContext(context)
                        contexts.saveContext(context, request, response)
                        response.sendRedirect("/")
                    }
                }
                .failureHandler { request, response, _ -> reject(request, response, "failed") }
        }
    }

    private fun reject(request: HttpServletRequest, response: HttpServletResponse, reason: String) {
        SecurityContextHolder.clearContext()
        request.getSession(false)?.invalidate()
        response.sendRedirect("/login?oidc=$reason")
    }
}
