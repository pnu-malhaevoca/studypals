package com.studypals.studypals.modules.room.api;

import com.studypals.studypals.global.security.MemberDetails;
import com.studypals.studypals.global.security.annotation.LoginMember;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.room.application.RoomChatCommandService;
import com.studypals.studypals.modules.room.application.RoomCommandService;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.RoomQueryService;
import com.studypals.studypals.modules.room.application.dto.request.ChatSendRequest;
import com.studypals.studypals.modules.room.application.dto.request.HeartbeatRequest;
import com.studypals.studypals.modules.room.application.dto.request.JoinByCodeRequest;
import com.studypals.studypals.modules.room.application.dto.request.RoomCreateRequest;
import com.studypals.studypals.modules.room.application.dto.request.RoomUpdateRequest;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import com.studypals.studypals.modules.room.application.dto.response.HeartbeatResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomResponse;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/rooms")
public class RoomController {

    private final RoomQueryService roomQueryService;
    private final RoomCommandService roomCommandService;
    private final RoomPresenceService roomPresenceService;
    private final RoomChatCommandService roomChatCommandService;

    // 5초마다 폴링되므로 회원 엔티티를 조회하는 @LoginMember 대신 토큰의 회원 id만 쓴다.
    @GetMapping
    public ResponseEntity<RoomListResponse> listRooms(@AuthenticationPrincipal final MemberDetails memberDetails) {
        // M6 측정용 잘못된 버전: 방 목록 조회를 항상 실패시킨다. 측정 후 git revert로 되돌린다.
        throw new IllegalStateException("M6 측정용 잘못된 버전");
    }

    @PostMapping
    public ResponseEntity<RoomResponse> createRoom(@LoginMember final Member member,
                                                   @RequestBody final RoomCreateRequest request) {
        return ResponseEntity.ok(roomCommandService.createRoom(member.getId(), request));
    }

    @PatchMapping("/{rid}")
    public ResponseEntity<RoomResponse> updateRoom(@PathVariable final Long rid,
                                                   @AuthenticationPrincipal final MemberDetails memberDetails,
                                                   @RequestBody final RoomUpdateRequest request) {
        return ResponseEntity.ok(roomCommandService.updateRoom(memberDetails.memberId(), rid, request));
    }

    @DeleteMapping("/{rid}")
    public ResponseEntity<Map<String, Boolean>> deleteRoom(@PathVariable final Long rid,
                                                           @AuthenticationPrincipal final MemberDetails memberDetails) {
        return ResponseEntity.ok(roomCommandService.deleteRoom(memberDetails.memberId(), rid));
    }

    @PostMapping("/join-code")
    public ResponseEntity<Map<String, Long>> joinByCode(@LoginMember final Member member,
                                                        @RequestBody final JoinByCodeRequest request) {
        return ResponseEntity.ok(roomCommandService.joinByCode(member.getId(), request));
    }

    @PostMapping("/{rid}/heartbeat")
    public ResponseEntity<HeartbeatResponse> heartbeat(@PathVariable final Long rid,
                                                       @AuthenticationPrincipal final MemberDetails memberDetails,
                                                       @RequestBody final HeartbeatRequest request) {
        return ResponseEntity.ok(roomPresenceService.heartbeat(memberDetails.memberId(), rid, request));
    }

    @PostMapping("/{rid}/leave")
    public ResponseEntity<Map<String, Boolean>> leave(@PathVariable final Long rid,
                                                      @AuthenticationPrincipal final MemberDetails memberDetails) {
        return ResponseEntity.ok(roomPresenceService.leave(memberDetails.memberId(), rid));
    }

    @PostMapping("/{rid}/chat")
    public ResponseEntity<ChatMessageResponse> sendChat(@PathVariable final Long rid,
                                                        @AuthenticationPrincipal final MemberDetails memberDetails,
                                                        @RequestBody final ChatSendRequest request) {
        return ResponseEntity.ok(roomChatCommandService.sendChat(memberDetails.memberId(), rid, request));
    }
}
