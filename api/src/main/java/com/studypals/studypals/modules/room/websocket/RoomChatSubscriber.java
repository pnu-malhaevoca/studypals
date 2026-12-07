package com.studypals.studypals.modules.room.websocket;

import com.studypals.studypals.modules.room.application.RoomChatBroadcaster;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

/** Redis Pub/Sub 채널(chat:room:{roomId})에서 받은 이벤트를 이 파드의 웹소켓 연결에 전달한다. */
@Component
public class RoomChatSubscriber implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(RoomChatSubscriber.class);

    private final RoomChatSessionRegistry registry;

    public RoomChatSubscriber(final RoomChatSessionRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void onMessage(final Message message, final byte[] pattern) {
        final String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        try {
            final Long roomId = Long.parseLong(channel.substring(RoomChatBroadcaster.CHANNEL_PREFIX.length()));
            registry.broadcast(roomId, new String(message.getBody(), StandardCharsets.UTF_8));
        } catch (final RuntimeException e) {
            // 한 이벤트의 오류가 구독 전체를 멈추지 않게 한다.
            log.warn("방 채팅 이벤트 처리 실패: channel={}", channel, e);
        }
    }
}
