package com.anike.beam.config;

import com.anike.beam.device.DeviceRegistry;
import com.anike.beam.security.StompPrincipal;
import com.anike.beam.security.TokenService;
import java.security.Principal;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final TokenService tokenService;
    private final DeviceRegistry registry;
    private final ThreadPoolTaskScheduler heartbeatScheduler;

    public WebSocketConfig(
            TokenService tokenService,
            DeviceRegistry registry,
            ThreadPoolTaskScheduler webSocketHeartbeatScheduler) {
        this.tokenService = tokenService;
        this.registry = registry;
        this.heartbeatScheduler = webSocketHeartbeatScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .addInterceptors(new OriginCheckHandshakeInterceptor());
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue")
                .setHeartbeatValue(new long[] {10_000, 10_000})
                .setTaskScheduler(heartbeatScheduler);
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null) {
                    return message;
                }
                if (StompCommand.CONNECT.equals(accessor.getCommand())) {
                    String token = readToken(accessor);
                    String deviceId = tokenService.verify(token).orElse(null);
                    if (deviceId == null || registry.get(deviceId).isEmpty()) {
                        throw new MessagingException("Invalid or expired device token");
                    }
                    Principal principal = new StompPrincipal(deviceId);
                    accessor.setUser(principal);
                    if (accessor.getSessionId() != null) {
                        registry.bindSession(accessor.getSessionId(), deviceId);
                    }
                }
                return message;
            }
        });
    }

    private static String readToken(StompHeaderAccessor accessor) {
        String authorization = accessor.getFirstNativeHeader("Authorization");
        if (authorization == null) {
            authorization = accessor.getFirstNativeHeader("authorization");
        }
        if (authorization != null) {
            String trimmed = authorization.trim();
            if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return trimmed.substring(7).trim();
            }
            return trimmed;
        }
        String token = accessor.getFirstNativeHeader("token");
        return token == null ? null : token.trim();
    }
}
