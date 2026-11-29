package com.bit.scmu_taotao.config;

import com.bit.scmu_taotao.interceptor.WebSocketAuthHandshakeInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.Set;

/**
 * WebSocket(STOMP) 配置
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Set<String> CLIENT_SEND_DESTINATIONS = Set.of(
            "/app/messages/send",
            "/app/messages/send/media"
    );

    private static final Set<String> CLIENT_SUBSCRIBE_DESTINATIONS = Set.of(
            "/user/queue/messages",
            "/user/queue/messages/ack",
            "/user/queue/errors"
    );

    @Autowired
    private WebSocketAuthHandshakeInterceptor webSocketAuthHandshakeInterceptor;

    @Autowired
    private WebSocketPrincipalHandshakeHandler webSocketPrincipalHandshakeHandler;

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws/messages")
                .addInterceptors(webSocketAuthHandshakeInterceptor)
                .setHandshakeHandler(webSocketPrincipalHandshakeHandler)
                .setAllowedOriginPatterns("*")
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                MessageHeaders headers = message.getHeaders();
                SimpMessageType type = SimpMessageHeaderAccessor.getMessageType(headers);
                // 协议控制帧沿用原有流程。
                if (type != SimpMessageType.MESSAGE && type != SimpMessageType.SUBSCRIBE) {
                    return message;
                }

                String destination = SimpMessageHeaderAccessor.getDestination(headers);
                if (destination == null) {
                    return null;
                }
                if (type == SimpMessageType.MESSAGE) {
                    boolean allowed = StompHeaderAccessor.getCommand(headers) == StompCommand.SEND
                            && CLIENT_SEND_DESTINATIONS.contains(destination);
                    return allowed ? message : null;
                }
                return CLIENT_SUBSCRIBE_DESTINATIONS.contains(destination) ? message : null;
            }
        });
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }
}
