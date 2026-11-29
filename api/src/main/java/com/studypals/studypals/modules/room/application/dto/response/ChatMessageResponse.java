package com.studypals.studypals.modules.room.application.dto.response;

public record ChatMessageResponse(

        String id,

        Long memberId,

        String name,

        String text,

        long sentAt
) {

}
