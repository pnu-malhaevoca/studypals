package com.studypals.studypals.modules.room.api;

import com.studypals.studypals.modules.room.application.RoomChatTransport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 대시보드 전용: 채팅 전송 방식 스위치(Redis {@code config:chat:transport}) 조회 · 변경 (#59).
 *
 * <p>관리자 대시보드는 Redis 비밀번호를 모르게 해 두었으므로, 값을 바꾸는 일은 api가 대신한다.
 * 외부 Route에서는 nginx가 {@code /api/internal/}을 막고, 클러스터 안에서도 관리자 대시보드와 같은
 * 토큰({@code INTERNAL_API_TOKEN})을 {@code X-Internal-Token} 헤더로 보내야 한다.
 * 토큰이 설정되지 않은 환경에서는 없는 경로처럼 404를 돌려준다.
 */
@RestController
@RequestMapping("/api/internal/chat-transport")
public class InternalChatTransportController {

    static final String TOKEN_HEADER = "X-Internal-Token";

    private final RoomChatTransport chatTransport;
    private final byte[] token;

    public InternalChatTransportController(
            final RoomChatTransport chatTransport, @Value("${app.internal-token:}") final String token) {
        this.chatTransport = chatTransport;
        this.token = StringUtils.hasText(token) ? token.strip().getBytes(StandardCharsets.UTF_8) : null;
    }

    @GetMapping
    public ResponseEntity<ChatTransportResponse> get(
            @RequestHeader(value = TOKEN_HEADER, required = false) final String given) {
        final HttpStatus denied = deny(given);
        if (denied != null) {
            return ResponseEntity.status(denied).build();
        }
        return ResponseEntity.ok(new ChatTransportResponse(chatTransport.stored()));
    }

    @PutMapping
    public ResponseEntity<ChatTransportResponse> change(
            @RequestHeader(value = TOKEN_HEADER, required = false) final String given,
            @RequestBody final ChatTransportRequest request) {
        final HttpStatus denied = deny(given);
        if (denied != null) {
            return ResponseEntity.status(denied).build();
        }
        final String transport = request == null ? null : request.transport();
        if (!RoomChatTransport.WEBSOCKET.equals(transport) && !RoomChatTransport.POLLING.equals(transport)) {
            return ResponseEntity.badRequest().build();
        }
        return ResponseEntity.ok(new ChatTransportResponse(chatTransport.change(transport)));
    }

    /** 통과하면 null. 토큰이 없으면 404(기능 꺼짐), 틀리면 401. 비교는 길이와 관계없이 일정한 시간으로 한다. */
    private HttpStatus deny(final String given) {
        if (token == null) {
            return HttpStatus.NOT_FOUND;
        }
        final byte[] candidate = given == null ? new byte[0] : given.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(token, candidate) ? null : HttpStatus.UNAUTHORIZED;
    }

    public record ChatTransportRequest(String transport) {
    }

    public record ChatTransportResponse(String transport) {
    }
}
