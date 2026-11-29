package com.studypals.studypals.modules.planner.application.convenience;

import static com.studypals.studypals.modules.planner.exception.PlannerExceptionType.NOT_FOUND_TASK;

import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.planner.exception.PlannerException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskConvenience {

    private final TaskRepository taskRepository;

    public Task getValidateExistTask(final Long taskId, final Long memberId) {
        return taskRepository.findByIdAndMemberId(taskId, memberId)
                .orElseThrow(() -> new PlannerException(NOT_FOUND_TASK));
    }
}
