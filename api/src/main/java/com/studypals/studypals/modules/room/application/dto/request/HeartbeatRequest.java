package com.studypals.studypals.modules.room.application.dto.request;

public record HeartbeatRequest(

        Integer seat,

        String status,

        Long taskId,

        String chatAfter
) {

}
