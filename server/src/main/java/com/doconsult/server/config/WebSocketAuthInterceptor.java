package com.doconsult.server.config;

import com.doconsult.server.repository.AppointmentRepository;
import com.doconsult.server.repository.UserRepository;
import com.doconsult.server.security.JwtTokenProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Component;

import java.security.Principal;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Authenticates STOMP CONNECT with the JWT and authorizes every SUBSCRIBE / SEND:
 * consultation topics are readable and writable only by that appointment's doctor and patient.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    // Per-appointment destinations clients may subscribe to / send to
    private static final String UUID_RE = "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})";
    private static final Pattern SUBSCRIBE_DESTINATION =
            Pattern.compile("^/topic/(chat|signal|call-status)/" + UUID_RE + "$");
    private static final Pattern SEND_DESTINATION =
            Pattern.compile("^/app/(chat|signal)/" + UUID_RE + "$");
    // Session attribute caching the appointments this connection is already authorized for,
    // so signaling bursts (ICE candidates) don't hit the database on every frame
    private static final String AUTHORIZED_APPOINTMENTS = "authorizedAppointments";
    /** Session attribute holding the connected user's id (UUID). */
    public static final String USER_ID_ATTRIBUTE = "userId";

    private final JwtTokenProvider jwtTokenProvider;
    private final UserDetailsService userDetailsService;
    private final AppointmentRepository appointmentRepository;
    private final UserRepository userRepository;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        switch (accessor.getCommand()) {
            case CONNECT -> authenticate(accessor);
            case SUBSCRIBE -> authorize(accessor, SUBSCRIBE_DESTINATION);
            case SEND -> authorize(accessor, SEND_DESTINATION);
            default -> { }
        }
        return message;
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String authHeader = accessor.getFirstNativeHeader("Authorization");
        // Drop the token from the frame so it isn't propagated or written to logs if CONNECT is rejected
        accessor.removeNativeHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new AccessDeniedException("Missing bearer token");
        }
        String token = authHeader.substring(7);
        try {
            String username = jwtTokenProvider.extractUsername(token);
            UserDetails userDetails = userDetailsService.loadUserByUsername(username);
            if (!jwtTokenProvider.isTokenValid(token, userDetails) || !userDetails.isEnabled()) {
                throw new AccessDeniedException("Invalid token");
            }
            accessor.setUser(new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities()));
            Map<String, Object> attributes = accessor.getSessionAttributes();
            if (attributes != null) {
                userRepository.findByEmail(username).ifPresent(u -> attributes.put(USER_ID_ATTRIBUTE, u.getId()));
            }
            log.debug("WebSocket authenticated user: {}", username);
        } catch (AccessDeniedException e) {
            throw e;
        } catch (Exception e) {
            log.warn("WebSocket authentication failed: {}", e.getMessage());
            throw new AccessDeniedException("Invalid token");
        }
    }

    private void authorize(StompHeaderAccessor accessor, Pattern allowed) {
        Principal user = accessor.getUser();
        String destination = accessor.getDestination();
        if (user == null) {
            throw new AccessDeniedException("Not authenticated");
        }
        Matcher m = destination == null ? null : allowed.matcher(destination);
        if (m == null || !m.matches()) {
            log.warn("Rejected {} to {} by {}", accessor.getCommand(), destination, user.getName());
            throw new AccessDeniedException("Destination not allowed");
        }
        UUID appointmentId = UUID.fromString(m.group(2));
        Set<UUID> authorized = authorizedAppointments(accessor);
        if (authorized != null && authorized.contains(appointmentId)) {
            return;
        }
        if (!appointmentRepository.isParticipant(appointmentId, user.getName())) {
            log.warn("Rejected {} to {} by non-participant {}", accessor.getCommand(), destination, user.getName());
            throw new AccessDeniedException("Not a participant of this appointment");
        }
        if (authorized != null) {
            authorized.add(appointmentId);
        }
    }

    @SuppressWarnings("unchecked")
    private Set<UUID> authorizedAppointments(StompHeaderAccessor accessor) {
        Map<String, Object> attributes = accessor.getSessionAttributes();
        if (attributes == null) {
            return null;
        }
        return (Set<UUID>) attributes.computeIfAbsent(AUTHORIZED_APPOINTMENTS, k -> ConcurrentHashMap.newKeySet());
    }
}
