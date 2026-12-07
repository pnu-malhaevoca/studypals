package com.studypals.studypals.modules.room.application.dto.request;

public record HeartbeatRequest(

        Integer seat,

        String status,

        Long taskId,

        String chatAfter,

        // 클라이언트가 채팅 웹소켓에 연결돼 있는지. 연결돼 있고 전환 스위치가 웹소켓이면 하트비트에는 채팅을 싣지 않는다(5초 넘게 못 받은 것만 보강).
        Boolean wsConnected
) {

}
