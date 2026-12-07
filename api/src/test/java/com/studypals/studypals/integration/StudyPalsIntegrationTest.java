package com.studypals.studypals.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.studypals.studypals.global.util.CacheRedisUtil;
import com.studypals.studypals.modules.member.application.MemberCommandService;
import com.studypals.studypals.modules.member.application.MemberCommandService.SessionResult;
import com.studypals.studypals.modules.member.application.dto.request.CharacterUpdateRequest;
import com.studypals.studypals.modules.member.application.dto.request.SignUpRequest;
import com.studypals.studypals.modules.member.domain.CharacterType;
import com.studypals.studypals.modules.member.domain.Member;
import com.studypals.studypals.modules.member.domain.dao.MemberRepository;
import com.studypals.studypals.modules.planner.application.DailyPlanCommandService;
import com.studypals.studypals.modules.planner.application.PlannerQueryService;
import com.studypals.studypals.modules.planner.application.SubjectCommandService;
import com.studypals.studypals.modules.planner.application.TaskCommandService;
import com.studypals.studypals.modules.planner.application.dto.request.DailyPlanUpdateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.SubjectCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.request.TaskCreateRequest;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerHistoryResponse;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerResponse;
import com.studypals.studypals.modules.planner.domain.DailyPlan;
import com.studypals.studypals.modules.planner.domain.DailyPlanTask;
import com.studypals.studypals.modules.planner.domain.Task;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanRepository;
import com.studypals.studypals.modules.planner.domain.dao.DailyPlanTaskRepository;
import com.studypals.studypals.modules.planner.domain.dao.TaskRepository;
import com.studypals.studypals.modules.room.application.RoomCommandService;
import com.studypals.studypals.modules.room.application.RoomPresenceService;
import com.studypals.studypals.modules.room.application.RoomQueryService;
import com.studypals.studypals.modules.room.application.dto.request.HeartbeatRequest;
import com.studypals.studypals.modules.room.application.dto.request.RoomCreateRequest;
import com.studypals.studypals.modules.room.application.dto.response.HeartbeatResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse;
import com.studypals.studypals.modules.room.application.dto.response.RoomListResponse.RoomListItem;
import com.studypals.studypals.modules.room.application.dto.response.RoomResponse;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest
class StudyPalsIntegrationTest {

    // PR 파이프라인(Tekton) 파드에는 Docker가 없어서 Testcontainers를 쓸 수 없다.
    // TEST_DB_URL이 있으면 sidecar로 띄운 PostgreSQL · Redis에 붙고, 없으면 Testcontainers로 띄운다.
    private static final String EXTERNAL_DB_URL = System.getenv("TEST_DB_URL");

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    private static final String ROOM_LIST_CACHE_KEY = "cache:room:list";

    @DynamicPropertySource
    static void registerProperties(final DynamicPropertyRegistry registry) {
        if (EXTERNAL_DB_URL != null) {
            // 테스트용 application.yml이 main 설정을 가리므로 접속 정보를 여기서 모두 넣는다.
            registry.add("spring.datasource.url", () -> EXTERNAL_DB_URL);
            registry.add("spring.datasource.username", () -> requiredEnv("TEST_DB_USERNAME"));
            registry.add("spring.datasource.password", () -> requiredEnv("TEST_DB_PASSWORD"));
            registry.add("spring.data.redis.host", () -> requiredEnv("TEST_REDIS_HOST"));
            registry.add("spring.data.redis.port", () -> requiredEnv("TEST_REDIS_PORT"));
            return;
        }
        // 컨테이너는 테스트 JVM이 끝날 때 Testcontainers(Ryuk)가 정리한다.
        POSTGRES.start();
        REDIS.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    private static String requiredEnv(final String name) {
        final String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("TEST_DB_URL을 쓰려면 " + name + " 환경변수도 필요합니다.");
        }
        return value;
    }

    @Autowired
    private MemberCommandService memberCommandService;

    @Autowired
    private SubjectCommandService subjectCommandService;

    @Autowired
    private TaskCommandService taskCommandService;

    @Autowired
    private DailyPlanCommandService dailyPlanCommandService;

    @Autowired
    private PlannerQueryService plannerQueryService;

    @Autowired
    private RoomCommandService roomCommandService;

    @Autowired
    private RoomPresenceService roomPresenceService;

    @Autowired
    private RoomQueryService roomQueryService;

    @Autowired
    private CacheRedisUtil cacheRedisUtil;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private TaskRepository taskRepository;

    @Autowired
    private DailyPlanRepository dailyPlanRepository;

    @Autowired
    private DailyPlanTaskRepository dailyPlanTaskRepository;

    @Autowired
    private ObjectProvider<UserDetailsService> userDetailsServices;

    @Test
    @DisplayName("[성공] Boot 기본 인메모리 사용자를 만들지 않아 시작할 때 임의 비밀번호 로그가 남지 않는다.")
    void Boot_기본_인메모리_사용자를_만들지_않아_시작할_때_임의_비밀번호_로그가_남지_않는다() {
        assertThat(userDetailsServices.getIfAvailable()).isNull();
    }

    @Test
    @DisplayName("[성공] 분리된 회원 엔티티로 캐릭터를 변경해도 DB에 반영된다.")
    void 분리된_회원_엔티티로_캐릭터를_변경해도_DB에_반영된다() {
        final SessionResult session = memberCommandService.signUp(
                new SignUpRequest("charuser1", "password123", "캐릭터테스터"));
        final Member detachedMember = memberRepository.findById(session.user().id()).orElseThrow();
        final CharacterType target = detachedMember.getCharacter() == CharacterType.DOG
                ? CharacterType.CAT_BLACK
                : CharacterType.DOG;

        memberCommandService.updateCharacter(detachedMember, new CharacterUpdateRequest(target.getValue()));

        final Member reloaded = memberRepository.findById(session.user().id()).orElseThrow();
        assertThat(reloaded.getCharacter()).isEqualTo(target);
    }

    @Test
    @DisplayName("[성공] 플래너 저장 시 목표 시간·한마디·할 일 목록이 모두 유지된다.")
    void 플래너_저장_시_목표_시간_한마디_할_일_목록이_모두_유지된다() {
        final SessionResult session = memberCommandService.signUp(
                new SignUpRequest("planuser1", "password123", "플래너테스터"));
        final Long memberId = session.user().id();

        final PlannerResponse afterSubject = subjectCommandService.createSubject(
                memberId, new SubjectCreateRequest("자료구조", "#336699"));
        final Long subjectId = afterSubject.subjects().getFirst().id();
        final PlannerResponse afterTask = taskCommandService.createTask(
                memberId, new TaskCreateRequest(subjectId, "트리 복습", false));
        final Long taskId = afterTask.tasks().getFirst().id();

        final PlannerResponse saved = dailyPlanCommandService.putDailyPlan(
                memberId, new DailyPlanUpdateRequest(240, List.of(taskId), "오늘도 집중"));

        assertThat(saved.day().goalMin()).isEqualTo(240);
        assertThat(saved.day().memo()).isEqualTo("오늘도 집중");
        assertThat(saved.day().taskIds()).containsExactly(taskId);
    }

    @Test
    @DisplayName("[성공] 할 일을 삭제해도 지난 날짜의 데일리 플래너 기록은 유지된다.")
    void 할_일을_삭제해도_지난_날짜의_데일리_플래너_기록은_유지된다() {
        final SessionResult session = memberCommandService.signUp(
                new SignUpRequest("histuser1", "password123", "기록테스터"));
        final Long memberId = session.user().id();

        final PlannerResponse afterSubject = subjectCommandService.createSubject(
                memberId, new SubjectCreateRequest("운영체제", "#ff6b6b"));
        final Long subjectId = afterSubject.subjects().getFirst().id();
        final PlannerResponse afterTask = taskCommandService.createTask(
                memberId, new TaskCreateRequest(subjectId, "세마포어", true));
        final Long taskId = afterTask.tasks().getFirst().id();

        final LocalDate yesterday = LocalDate.now(StudyRecordService.KST).minusDays(1);
        final DailyPlan pastPlan = dailyPlanRepository.save(
                DailyPlan.builder().memberId(memberId).planDate(yesterday).build());
        final Task task = taskRepository.findById(taskId).orElseThrow();
        dailyPlanTaskRepository.save(
                DailyPlanTask.builder().dailyPlan(pastPlan).task(task).itemOrder(0).build());

        taskCommandService.deleteTask(memberId, taskId);

        // findAllByDailyPlanIdOrderByItemOrderAsc는 task를 조인해 soft delete된 할 일을 걸러 내므로,
        // 행이 남았는지는 조인 없는 쿼리로 보고 화면에 쓰이는 값은 최근 7일 기록의 planned로 확인한다.
        assertThat(dailyPlanTaskRepository.findAllByDailyPlanIdIn(List.of(pastPlan.getId()))).hasSize(1);
        final String yesterdayText = yesterday.format(DateTimeFormatter.BASIC_ISO_DATE);
        final PlannerHistoryResponse history = plannerQueryService.getHistory(memberId);
        assertThat(history.days())
                .filteredOn(day -> day.date().equals(yesterdayText))
                .singleElement()
                .extracting(PlannerHistoryResponse.HistoryDayItem::planned)
                .isEqualTo(1);
    }

    @Test
    @DisplayName("[성공] 방 입장 후 첫 하트비트가 트랜잭션 오류 없이 정상 처리된다.")
    void 방_입장_후_첫_하트비트가_트랜잭션_오류_없이_정상_처리된다() {
        final SessionResult session = memberCommandService.signUp(
                new SignUpRequest("roomuser1", "password123", "방테스터"));
        final Long memberId = session.user().id();
        final RoomResponse room = roomCommandService.createRoom(
                memberId, new RoomCreateRequest("집중방", 4, false));

        final HeartbeatResponse heartbeat = roomPresenceService.heartbeat(
                memberId, room.room().id(), new HeartbeatRequest(0, "STUDYING", null, null, null));

        assertThat(heartbeat.members()).hasSize(1);
        assertThat(heartbeat.members().getFirst().seat()).isEqualTo(0);
        assertThat(heartbeat.seatTaken()).isFalse();
    }

    @Test
    @DisplayName("[성공] Redis에 캐시된 방 목록에서도 비공개 방은 권한 있는 회원에게만 코드와 함께 보인다.")
    void Redis에_캐시된_방_목록에서도_비공개_방은_권한_있는_회원에게만_코드와_함께_보인다() {
        final Long ownerId = memberCommandService.signUp(
                new SignUpRequest("listowner1", "password123", "방장")).user().id();
        final Long otherId = memberCommandService.signUp(
                new SignUpRequest("listother1", "password123", "다른회원")).user().id();
        final RoomResponse privateRoom = roomCommandService.createRoom(
                ownerId, new RoomCreateRequest("비밀방", 6, true));
        final Long privateRoomId = privateRoom.room().id();

        // 방 생성이 캐시를 지웠으므로 한 번 조회해 다시 채운 뒤, 두 회원 모두 Redis에서 꺼낸 목록으로 확인한다.
        roomQueryService.listRooms(ownerId);
        assertThat(cacheRedisUtil.get(ROOM_LIST_CACHE_KEY)).isNotNull();
        final RoomListResponse otherList = roomQueryService.listRooms(otherId);
        final RoomListResponse ownerList = roomQueryService.listRooms(ownerId);

        assertThat(otherList.rooms()).extracting(RoomListItem::id).doesNotContain(privateRoomId);
        assertThat(ownerList.rooms())
                .filteredOn(item -> item.id().equals(privateRoomId))
                .singleElement()
                .satisfies(item -> {
                    assertThat(item.isPrivate()).isTrue();
                    assertThat(item.code()).isEqualTo(privateRoom.room().code());
                });
    }

    @Test
    @DisplayName("[성공] 방을 만들면 방 목록 캐시가 지워져 다음 조회에 새 방이 바로 보인다.")
    void 방을_만들면_방_목록_캐시가_지워져_다음_조회에_새_방이_바로_보인다() {
        final Long memberId = memberCommandService.signUp(
                new SignUpRequest("listuser1", "password123", "목록테스터")).user().id();
        roomQueryService.listRooms(memberId);
        assertThat(cacheRedisUtil.get(ROOM_LIST_CACHE_KEY)).isNotNull();

        final RoomResponse created = roomCommandService.createRoom(
                memberId, new RoomCreateRequest("새 방", 4, false));

        assertThat(cacheRedisUtil.get(ROOM_LIST_CACHE_KEY)).isNull();
        assertThat(roomQueryService.listRooms(memberId).rooms())
                .extracting(RoomListItem::id)
                .contains(created.room().id());
    }
}
