package ru.ravel.ultracker.access.security

import org.springframework.security.core.GrantedAuthority
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.security.core.userdetails.UsernameNotFoundException
import org.springframework.stereotype.Service
import ru.ravel.ultracker.web.UiWorkspaceStore

class UltrackerUserPrincipal(
    val userId: String,
    private val handle: String,
    private val passwordHash: String,
    private val active: Boolean
) : UserDetails {
    override fun getAuthorities(): Collection<GrantedAuthority> = listOf(SimpleGrantedAuthority("ROLE_USER"))
    override fun getPassword(): String = passwordHash
    override fun getUsername(): String = handle
    override fun isAccountNonExpired(): Boolean = true
    override fun isAccountNonLocked(): Boolean = true
    override fun isCredentialsNonExpired(): Boolean = true
    override fun isEnabled(): Boolean = active

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

@Service
class UltrackerUserDetailsService(
    private val store: UiWorkspaceStore
) : UserDetailsService {

    override fun loadUserByUsername(username: String): UserDetails {
        val user = store.findUserByLogin(username)
            ?: throw UsernameNotFoundException("User '$username' not found")
        return UltrackerUserPrincipal(
            userId = user.id,
            handle = user.handle,
            passwordHash = user.passwordHash,
            active = user.enabled
        )
    }
}
