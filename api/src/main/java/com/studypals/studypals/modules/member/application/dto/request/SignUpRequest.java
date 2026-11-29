package com.studypals.studypals.modules.member.application.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SignUpRequest(

        @NotBlank(message = "아이디는 영문 소문자·숫자 3~20자예요")
        @Pattern(regexp = "^\\s*[a-zA-Z0-9]{3,20}\\s*$", message = "아이디는 영문 소문자·숫자 3~20자예요")
        String username,

        @NotBlank(message = "비밀번호는 6~72자로 입력해 주세요")
        @Size(min = 6, max = 72, message = "비밀번호는 6~72자로 입력해 주세요")
        String password,

        @NotBlank(message = "닉네임은(는) 1~12자로 입력해 주세요")
        @Size(max = 12, message = "닉네임은(는) 1~12자로 입력해 주세요")
        String name
) {

}
