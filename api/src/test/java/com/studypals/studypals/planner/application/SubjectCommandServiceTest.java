package com.studypals.studypals.planner.application;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.EXCEED_MAX_SUBJECTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import com.studypals.studypals.member.MemberFixture;
import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.planner.application.PlannerQueryService;
import com.studypals.studypals.modules.planner.application.SubjectCommandService;
import com.studypals.studypals.modules.planner.application.convenience.DailyPlanConvenience;
import com.studypals.studypals.modules.planner.application.convenience.SubjectConvenience;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.Subject;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.SubjectRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import com.studypals.studypals.planner.SubjectFixture;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SubjectCommandServiceTest {

    @InjectMocks
    private SubjectCommandService subjectCommandService;

    @Mock
    private SubjectRepository subjectRepository;

    @Mock
    private TaskRepository taskRepository;

    @Mock
    private DailyPlanTaskRepository dailyPlanTaskRepository;

    @Mock
    private MemberConvenience memberConvenience;

    @Mock
    private SubjectConvenience subjectConvenience;

    @Mock
    private DailyPlanConvenience dailyPlanConvenience;

    @Mock
    private PlannerQueryService plannerQueryService;

    @Test
    @DisplayName("[성공] 과목 생성 시 회원 행을 잠그고 과목을 저장한 뒤 스냅샷 캐시를 비운다.")
    void 과목_생성_시_회원_행을_잠그고_과목을_저장한_뒤_스냅샷_캐시를_비운다() {
        final Long memberId = 1L;
        final SubjectCreateRequest request = new SubjectCreateRequest("알고리즘", "#ABCDEF");
        given(memberConvenience.getValidateExistMemberWithLock(memberId)).willReturn(MemberFixture.createMember());
        given(subjectRepository.countByMemberId(memberId)).willReturn(0L);
        given(plannerQueryService.getPlannerView(any(), any())).willReturn(
                new PlannerResponse(List.of(), List.of(), null, true, null, null)
        );

        final PlannerResponse response = subjectCommandService.createSubject(memberId, request);

        assertThat(response).isNotNull();
        verify(subjectRepository).save(any(Subject.class));
        verify(dailyPlanConvenience).evictTodayPlannerSnapshot(memberId);
    }

    @Test
    @DisplayName("[성공] 과목 수정 시 변경 전에서 변경 후 이름과 색상으로 바뀐다.")
    void 과목_수정_시_변경_전에서_변경_후_이름과_색상으로_바뀐다() {
        final Long memberId = 1L;
        final Long subjectId = 10L;
        final Subject subject = SubjectFixture.createSubject(memberId);
        assertThat(subject.getName()).isEqualTo("운영체제");
        assertThat(subject.getColor()).isEqualTo("#ff6b6b");

        given(subjectConvenience.getValidateExistSubject(subjectId, memberId)).willReturn(subject);
        given(plannerQueryService.getPlannerView(any(), any())).willReturn(
                new PlannerResponse(List.of(), List.of(), null, true, null, null)
        );

        subjectCommandService.updateSubject(memberId, subjectId, new SubjectUpdateRequest("네트워크", "#1234AB"));

        assertThat(subject.getName()).isEqualTo("네트워크");
        assertThat(subject.getColor()).isEqualTo("#1234ab");
        verify(dailyPlanConvenience).evictTodayPlannerSnapshot(memberId);
    }

    @Test
    @DisplayName("[실패] 과목이 20개 이상이면 추가 생성할 수 없다.")
    void 과목이_20개_이상이면_추가_생성할_수_없다() {
        final Long memberId = 1L;
        final SubjectCreateRequest request = new SubjectCreateRequest("알고리즘", "#abcdef");
        given(memberConvenience.getValidateExistMemberWithLock(memberId)).willReturn(MemberFixture.createMember());
        given(subjectRepository.countByMemberId(memberId)).willReturn(20L);

        assertThatThrownBy(() -> subjectCommandService.createSubject(memberId, request))
                .isInstanceOf(PlannerException.class)
                .hasMessage(EXCEED_MAX_SUBJECTS.errorMessage());
    }
}
