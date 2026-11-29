package com.studypals.studypals.modules.planner.api;

import com.studypals.studypals.global.security.annotation.LoginMember;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.planner.application.DailyPlanCommandService;
import com.studypals.studypals.modules.planner.application.DdayCommandService;
import com.studypals.studypals.modules.planner.application.PlannerQueryService;
import com.studypals.studypals.modules.planner.application.SubjectCommandService;
import com.studypals.studypals.modules.planner.application.TaskCommandService;
import com.studypals.studypals.modules.planner.application.TimetableCommandService;
import com.studypals.studypals.modules.planner.application.dto.request.DailyPlanUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.DdayUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.TaskCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.TaskUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.TimetableUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerHistoryResponse;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class PlannerController {

    private final PlannerQueryService plannerQueryService;
    private final SubjectCommandService subjectCommandService;
    private final TaskCommandService taskCommandService;
    private final DailyPlanCommandService dailyPlanCommandService;
    private final TimetableCommandService timetableCommandService;
    private final DdayCommandService ddayCommandService;

    @GetMapping("/planner")
    public ResponseEntity<PlannerResponse> getPlanner(@LoginMember final Member member,
                                                      @RequestParam(required = false) final String date) {
        return ResponseEntity.ok(plannerQueryService.getPlanner(member.getId(), date));
    }

    @GetMapping("/planner/history")
    public ResponseEntity<PlannerHistoryResponse> getHistory(@LoginMember final Member member) {
        return ResponseEntity.ok(plannerQueryService.getHistory(member.getId()));
    }

    @PostMapping("/subjects")
    public ResponseEntity<PlannerResponse> createSubject(@LoginMember final Member member,
                                                         @RequestBody final SubjectCreateRequest request) {
        return ResponseEntity.ok(subjectCommandService.createSubject(member.getId(), request));
    }

    @PatchMapping("/subjects/{sid}")
    public ResponseEntity<PlannerResponse> updateSubject(@PathVariable final Long sid,
                                                         @LoginMember final Member member,
                                                         @RequestBody final SubjectUpdateRequest request) {
        return ResponseEntity.ok(subjectCommandService.updateSubject(member.getId(), sid, request));
    }

    @DeleteMapping("/subjects/{sid}")
    public ResponseEntity<PlannerResponse> deleteSubject(@PathVariable final Long sid,
                                                         @LoginMember final Member member) {
        return ResponseEntity.ok(subjectCommandService.deleteSubject(member.getId(), sid));
    }

    @PostMapping("/tasks")
    public ResponseEntity<PlannerResponse> createTask(@LoginMember final Member member,
                                                      @RequestBody final TaskCreateRequest request) {
        return ResponseEntity.ok(taskCommandService.createTask(member.getId(), request));
    }

    @PatchMapping("/tasks/{tid}")
    public ResponseEntity<PlannerResponse> updateTask(@PathVariable final Long tid,
                                                      @LoginMember final Member member,
                                                      @RequestBody final TaskUpdateRequest request) {
        return ResponseEntity.ok(taskCommandService.updateTask(member.getId(), tid, request));
    }

    @DeleteMapping("/tasks/{tid}")
    public ResponseEntity<PlannerResponse> deleteTask(@PathVariable final Long tid,
                                                      @LoginMember final Member member) {
        return ResponseEntity.ok(taskCommandService.deleteTask(member.getId(), tid));
    }

    @PutMapping("/daily")
    public ResponseEntity<PlannerResponse> putDaily(@LoginMember final Member member,
                                                    @RequestBody final DailyPlanUpdateRequest request) {
        return ResponseEntity.ok(dailyPlanCommandService.putDailyPlan(member.getId(), request));
    }

    @PutMapping("/timetable")
    public ResponseEntity<PlannerResponse> putTimetable(@LoginMember final Member member,
                                                        @RequestBody final TimetableUpdateRequest request) {
        return ResponseEntity.ok(timetableCommandService.putTimetable(member.getId(), request));
    }

    @PutMapping("/dday")
    public ResponseEntity<PlannerResponse> putDday(@LoginMember final Member member,
                                                   @RequestBody final DdayUpdateRequest request) {
        return ResponseEntity.ok(ddayCommandService.putDday(member.getId(), request));
    }
}
