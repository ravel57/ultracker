package ru.ravel.ultracker.web

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.session.Session
import org.springframework.session.SessionRepository
import org.springframework.stereotype.Component
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.config.annotation.EnableWebSocket
import org.springframework.web.socket.config.annotation.WebSocketConfigurer
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator
import org.springframework.web.socket.handler.TextWebSocketHandler
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class UiStateChanged

@Configuration
@EnableScheduling
@EnableWebSocket
class UiEventsWebSocketConfig(
    private val handler: UiEventsWebSocket,
    @Value("\${ultracker.cors.allowed-origins:http://localhost:5173,http://localhost:8080,http://localhost:8088}")
    private val allowedOrigins: String
) : WebSocketConfigurer {
    override fun registerWebSocketHandlers(registry: WebSocketHandlerRegistry) {
        registry.addHandler(handler, "/api/ui/events")
            .addInterceptors(HttpSessionHandshakeInterceptor(emptyList()))
            .setAllowedOrigins(*allowedOrigins.split(',').map(String::trim).filter(String::isNotEmpty).toTypedArray())
    }
}

@Component
class UiEventsWebSocket(private val sessions: SessionRepository<out Session>) : TextWebSocketHandler() {
    private val connections = ConcurrentHashMap<String, WebSocketSession>()
    private val dirty = AtomicBoolean()

    override fun afterConnectionEstablished(session: WebSocketSession) {
        if (session.principal == null || session.attributes[HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME] !is String) {
            session.close(CloseStatus.POLICY_VIOLATION)
            return
        }
        connections[session.id] = ConcurrentWebSocketSessionDecorator(session, 5_000, 16_384)
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        connections.remove(session.id)
    }

    override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        remove(session, CloseStatus.SERVER_ERROR)
    }

    @EventListener(UiStateChanged::class)
    fun invalidate() {
        dirty.set(true)
    }

    @Scheduled(fixedDelay = 350)
    fun publishChanges() {
        if (!dirty.getAndSet(false)) return
        val message = TextMessage("""{"type":"state_changed"}""")
        connections.values.forEach { connection ->
            val sessionId = connection.attributes[HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME] as String
            val authenticated = sessions.findById(sessionId)
                ?.getAttribute<org.springframework.security.core.context.SecurityContext>(
                    HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY
                )?.authentication?.isAuthenticated == true
            if (!connection.isOpen || !authenticated) {
                remove(connection, CloseStatus.POLICY_VIOLATION)
            } else {
                try {
                    connection.sendMessage(message)
                } catch (_: IOException) {
                    remove(connection, CloseStatus.SERVER_ERROR)
                } catch (_: IllegalStateException) {
                    remove(connection, CloseStatus.SERVER_ERROR)
                }
            }
        }
    }

    private fun remove(session: WebSocketSession, status: CloseStatus) {
        connections.remove(session.id)
        try {
            if (session.isOpen) session.close(status)
        } catch (_: IOException) {
            // The connection is already absent from the registry.
        }
    }
}
