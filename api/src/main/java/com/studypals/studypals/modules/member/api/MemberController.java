package com.studypals.studypals.modules.member.api;

import com.studypals.studypals.global.security.annotation.LoginMember;
import com.studypals.studypals.modules.member.application.MemberCommandService;
import com.studypals.studypals.modules.member.application.MemberQueryService;
import com.studypals.studypals.modules.member.application.dto.request.CharacterUpdateRequest;
import com.studypals.studypals.modules.member.application.dto.response.AuthResponse;
import com.studypals.studypals.modules.member.application.dto.response.MeResponse;
import com.studypals.studypals.modules.member.domain.Member;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/me")
public class MemberController {

    private final MemberCommandService memberCommandService;
    private final MemberQueryService memberQueryService;

    @GetMapping
    public ResponseEntity<MeResponse> getMe(@LoginMember final Member member) {
        return ResponseEntity.ok(memberQueryService.getMe(member));
    }

    @PatchMapping
    public ResponseEntity<AuthResponse> updateMe(@LoginMember final Member member,
                                                 @RequestBody final CharacterUpdateRequest request) {
        return ResponseEntity.ok(memberCommandService.updateCharacter(member, request));
    }
}
