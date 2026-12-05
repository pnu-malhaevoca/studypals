package com.studypals.studypals.modules.room.application.dto.request;

public record HeartbeatRequest(

        Integer seat,

        String status,

        Long taskId,

        String chatAfter,

        // 클라이언트가 채팅 웹소켓에 연결돼 있는지. 연결돼 있고 전환 스위치가 웹소켓일 때만 하트비트에서 채팅을 뺀다.
        Boolean wsConnected
) {

}
