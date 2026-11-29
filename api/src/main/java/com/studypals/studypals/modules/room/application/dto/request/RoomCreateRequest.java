package com.studypals.studypals.modules.room.application.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;

public record RoomCreateRequest(

        String name,

        Integer max,

        @JsonProperty("private")
        Boolean isPrivate
) {

}
