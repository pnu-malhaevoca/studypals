package com.studypals.studypals.modules.room.application.dto.response;

import com.studypals.studypals.modules.room.application.dto.response.RoomResponse.RoomItem;
import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import java.util.List;

public record HeartbeatResponse(

        RoomItem room,

        List<MemberPresenceItem> members,

        boolean seatTaken,

        StudyRecordResponse me,

        List<ChatMessageResponse> chats,

        // 채팅 전달 방식(websocket · polling). 클라이언트가 이 값을 따라 연결을 맺거나 닫는다.
        String chatTransport
) {

    public record PlanBadge(
            Long subjectId,
            String name,
            String color,
            String task
    ) {

    }

    public record MemberPresenceItem(
            Long id,
            Integer seat,
            String status,
            Long subjectId,
            String subjectColor,
            String name,
            String character,
            PlanBadge plan,
            List<String> books,
            long todaySec
    ) {

    }
}
