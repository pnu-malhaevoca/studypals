package com.studypals.studypals.modules.room.application;

import static com.studypals.studypals.modules.room.exception.RoomExceptionType.ROOM_FULL;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.studypals.studypals.global.util.LockRedisUtil;
import com.studypals.studypals.modules.member.application.convenience.MemberConvenience;
import com.studypals.studypals.modules.member.application.dto.response.MemberProfileCache;
import com.studypals.studypals.modules.planner.application.convenience.DailyPlanConvenience;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerSnapshotCache;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerSnapshotCache.SubjectSnapshot;
import com.studypals.studypals.modules.planner.application.dto.response.PlannerSnapshotCache.TaskSnapshot;
import com.studypals.studypals.modules.room.application.convenience.RoomConvenience;
import com.studypals.studypals.modules.room.application.dto.request.HeartbeatRequest;
import com.studypals.studypals.modules.room.application.dto.response.ChatMessageResponse;
import com.studypals.studypals.modules.room.application.dto.response.HeartbeatResponse;
import com.studypals.studypals.modules.room.application.dto.response.HeartbeatResponse.MemberPresenceItem;
import com.studypals.studypals.modules.room.application.dto.response.HeartbeatResponse.PlanBadge;
import com.studypals.studypals.modules.room.application.dto.response.RoomInfoCache;
import com.studypals.studypals.modules.room.application.dto.response.RoomResponse.RoomItem;
import com.studypals.studypals.modules.room.domain.dao.RoomRepository;
import com.studypals.studypals.modules.room.exception.RoomException;
import com.studypals.studypals.modules.study.application.StudyRecordService;
import com.studypals.studypals.modules.study.application.dto.response.StudyRecordResponse;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RoomPresenceService {

    public static final String PRESENCE_KEY_PREFIX = "presence:";
    public static final String CHAT_KEY_PREFIX = "chat:";
    private static final String ROOM_LOCK_PREFIX = "lock:room:";
    private static final long STALE_MILLIS = 20_000L;
    private static final long LATE_CHAT_MILLIS = 5_000L;
    private static final Set<String> ALLOWED_STATUSES = Set.of("STUDYING", "AWAY", "BREAK", "IDLE");
    private static final String DEFAULT_BOOK_COLOR = "#c8a27a";
    private static final int MAX_DESK_BOOKS = 6;
    private static final int CHAT_FETCH_LIMIT = 50;

    private final RoomRepository roomRepository;

    private final RoomConvenience roomConvenience;
    private final MemberConvenience memberConvenience;
    private final DailyPlanConvenience dailyPlanConvenience;

    private final StudyRecordService studyRecordService;
    private final LockRedisUtil lockRedisUtil;
    private final RedisTemplate<String, String> redisTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final RoomChatMetrics chatMetrics;
    private final RoomChatTransport chatTransport;

    public RoomPresenceService(
            final RoomRepository roomRepository,
            final RoomConvenience roomConvenience,
            final MemberConvenience memberConvenience,
            final DailyPlanConvenience dailyPlanConvenience,
            final StudyRecordService studyRecordService,
            final LockRedisUtil lockRedisUtil,
            @Qualifier("stringRedisTemplate") final RedisTemplate<String, String> redisTemplate,
            final ObjectMapper objectMapper,
            final TransactionTemplate transactionTemplate,
            final RoomChatMetrics chatMetrics,
            final RoomChatTransport chatTransport) {
        this.roomRepository = roomRepository;
        this.roomConvenience = roomConvenience;
        this.memberConvenience = memberConvenience;
        this.dailyPlanConvenience = dailyPlanConvenience;
        this.studyRecordService = studyRecordService;
        this.lockRedisUtil = lockRedisUtil;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.chatMetrics = chatMetrics;
        this.chatTransport = chatTransport;
    }

    public HeartbeatResponse heartbeat(final Long memberId, final Long roomId, final HeartbeatRequest request) {
        final RoomInfoCache room = roomConvenience.getCachedRoomAndValidateAccess(roomId, memberId);
        final MemberProfileCache profile = memberConvenience.getCachedProfile(memberId);
        final PlannerSnapshotCache snapshot = dailyPlanConvenience.getTodayPlannerSnapshot(memberId);

        final HeartbeatStateResult stateResult = lockRedisUtil.withLock(ROOM_LOCK_PREFIX + roomId, () -> {
            final long nowMs = System.currentTimeMillis();
            final Map<Long, PresenceEntry> members = loadActiveMembers(roomId, nowMs, true);
            final PresenceEntry prev = members.get(memberId);

            if (prev == null && room.isFull(members.size())) {
                throw new RoomException(ROOM_FULL);
            }

            final SeatResolution seatResolution = resolveSeat(request.seat(), room.max(), members, memberId);
            final String status = resolveStatus(request.status(), seatResolution.seat());

            if (prev != null) {
                studyRecordService.addStudy(memberId, prev.status(), prev.ts(), nowMs, prev.subjectId());
            }

            final PlanBadge plan = resolveCurrentPlan(snapshot, request.taskId());
            final PresenceEntry current = new PresenceEntry(
                    seatResolution.seat(),
                    status,
                    nowMs,
                    plan != null ? plan.subjectId() : null,
                    plan != null ? plan.color() : null,
                    profile.name(),
                    profile.character(),
                    plan,
                    resolveDeskBooks(snapshot)
            );
            members.put(memberId, current);
            redisTemplate.opsForHash().put(
                    PRESENCE_KEY_PREFIX + roomId,
                    String.valueOf(memberId),
                    serialize(current)
            );

            return new HeartbeatStateResult(members, seatResolution.taken(), prev == null);
        });

        if (stateResult.firstEntry()) {
            transactionTemplate.executeWithoutResult(
                    status -> roomRepository.updateLastActiveAt(roomId, LocalDateTime.now()));
        }

        final List<MemberPresenceItem> memberItems = toMemberPresenceItems(stateResult.members());
        final StudyRecordResponse me = studyRecordService.getStudyToday(memberId);
        
        // 웹소켓으로 채팅을 듣는 중이면 하트비트에는 채팅을 싣지 않는다(아주 늦은 것만 보강). 연결이 끊겨 있으면(wsConnected=false)
        // 폴링으로 되돌아가 모두 받는다.
        final String transport = chatTransport.current();
        final boolean viaWebSocket = RoomChatTransport.WEBSOCKET.equals(transport)
                && Boolean.TRUE.equals(request.wsConnected());
        final List<ChatMessageResponse> chats = viaWebSocket
                ? readLateChats(roomId, request.chatAfter())
                : readChats(roomId, request.chatAfter());
        chatMetrics.recordDelivered(RoomChatMetrics.TRANSPORT_HTTP, chats.size());
        final RoomItem roomItem = new RoomItem(room.id(), room.name(), room.max(), room.isPrivate(), room.code(),
                room.isOwner(memberId), room.ownerId());


        return new HeartbeatResponse(roomItem, memberItems, stateResult.seatTaken(), me, chats, transport);
    }

    @Transactional
    public Map<String, Boolean> leave(final Long memberId, final Long roomId) {
        final boolean wasPresent = lockRedisUtil.withLock(ROOM_LOCK_PREFIX + roomId, () -> {
            final String key = PRESENCE_KEY_PREFIX + roomId;
            final Object raw = redisTemplate.opsForHash().get(key, String.valueOf(memberId));
            if (raw == null) {
                return false;
            }
            final PresenceEntry prev = deserialize(String.valueOf(raw));
            studyRecordService.addStudy(
                    memberId,
                    prev.status(),
                    prev.ts(),
                    System.currentTimeMillis(),
                    prev.subjectId()
            );
            redisTemplate.opsForHash().delete(key, String.valueOf(memberId));
            return true;
        });

        if (wasPresent) {
            roomRepository.updateLastActiveAt(roomId, LocalDateTime.now());
        }
        return Map.of("ok", true);
    }

    public int getActiveMemberCount(final Long roomId) {
        return loadActiveMembers(roomId, System.currentTimeMillis(), false).size();
    }

    public boolean isMemberActiveInRoom(final Long roomId, final Long memberId) {
        final Object raw = redisTemplate.opsForHash().get(PRESENCE_KEY_PREFIX + roomId, String.valueOf(memberId));
        if (raw == null) {
            return false;
        }
        final PresenceEntry entry = deserialize(String.valueOf(raw));
        return System.currentTimeMillis() - entry.ts() <= STALE_MILLIS;
    }

    private SeatResolution resolveSeat(final Integer requestedSeat, final int capacity,
                                       final Map<Long, PresenceEntry> members, final Long memberId) {
        Integer seat = requestedSeat;
        if (seat != null && (seat < 0 || seat >= capacity)) {
            seat = null;
        }
        final Integer candidateSeat = seat;
        final boolean taken = candidateSeat != null && members.entrySet().stream()
                .anyMatch(e -> !e.getKey().equals(memberId) && candidateSeat.equals(e.getValue().seat()));
        if (taken) {
            seat = null;
        }
        return new SeatResolution(seat, taken);
    }

    private String resolveStatus(final String rawStatus, final Integer seat) {
        if (seat == null) {
            return "IDLE";
        }
        return (rawStatus != null && ALLOWED_STATUSES.contains(rawStatus)) ? rawStatus : "IDLE";
    }

    private List<MemberPresenceItem> toMemberPresenceItems(final Map<Long, PresenceEntry> members) {
        return members.entrySet().stream()
                .map(entry -> {
                    final Long uid = entry.getKey();
                    final PresenceEntry m = entry.getValue();
                    return new MemberPresenceItem(
                            uid,
                            m.seat(),
                            m.status(),
                            m.subjectId(),
                            m.subjectColor(),
                            m.name(),
                            m.character(),
                            m.plan(),
                            m.books(),
                            studyRecordService.getTotalTodaySec(uid)
                    );
                })
                .toList();
    }

    private Map<Long, PresenceEntry> loadActiveMembers(final Long roomId, final long nowMs, final boolean cleanStale) {
        final String key = PRESENCE_KEY_PREFIX + roomId;
        final Map<Object, Object> rawEntries = redisTemplate.opsForHash().entries(key);
        final Map<Long, PresenceEntry> active = new HashMap<>();
        final List<Object> staleKeys = new ArrayList<>();

        for (final Map.Entry<Object, Object> entry : rawEntries.entrySet()) {
            final PresenceEntry parsed = deserialize(String.valueOf(entry.getValue()));
            if (nowMs - parsed.ts() > STALE_MILLIS) {
                staleKeys.add(entry.getKey());
            } else {
                active.put(Long.parseLong(String.valueOf(entry.getKey())), parsed);
            }
        }
        if (cleanStale && !staleKeys.isEmpty()) {
            redisTemplate.opsForHash().delete(key, staleKeys.toArray());
        }
        return active;
    }

    private PlanBadge resolveCurrentPlan(final PlannerSnapshotCache snapshot, final Long taskId) {
        final Map<Long, TaskSnapshot> tasksById = snapshot.tasks().stream()
                .collect(Collectors.toMap(TaskSnapshot::id, Function.identity()));
        final Set<Long> todayTaskIdSet = Set.copyOf(snapshot.todayTaskIds());
        final TaskSnapshot picked = (taskId != null && todayTaskIdSet.contains(taskId))
                ? tasksById.get(taskId)
                : null;

        final Long subjectId = picked != null
                ? picked.subjectId()
                : snapshot.timetable().get(String.valueOf(StudyRecordService.slotOf(System.currentTimeMillis())));

        if (subjectId == null) {
            return null;
        }
        final SubjectSnapshot subject = snapshot.subjects().stream()
                .filter(s -> s.id().equals(subjectId))
                .findFirst()
                .orElse(null);
        if (subject == null) {
            return null;
        }

        final TaskSnapshot task = picked != null
                ? picked
                : snapshot.todayTaskIds().stream()
                        .map(tasksById::get)
                        .filter(t -> t != null && t.subjectId().equals(subject.id()) && !t.done())
                        .findFirst()
                        .orElse(null);

        return new PlanBadge(
                subject.id(),
                subject.name(),
                subject.color(),
                task != null ? task.title() : null
        );
    }

    private List<String> resolveDeskBooks(final PlannerSnapshotCache snapshot) {
        final Map<Long, String> colorBySubjectId = snapshot.subjects().stream()
                .collect(Collectors.toMap(SubjectSnapshot::id, SubjectSnapshot::color));
        final Map<Long, TaskSnapshot> tasksById = snapshot.tasks().stream()
                .collect(Collectors.toMap(TaskSnapshot::id, Function.identity()));

        return snapshot.todayTaskIds().stream()
                .map(tasksById::get)
                .filter(t -> t != null && !t.done())
                .map(t -> colorBySubjectId.getOrDefault(t.subjectId(), DEFAULT_BOOK_COLOR))
                .limit(MAX_DESK_BOOKS)
                .toList();
    }

    /**
     * 웹소켓으로 듣는 중에도 Pub/Sub이 한 번 놓친 채팅(Redis 순간 오류, 구독 재연결)을 건지는 안전망이다.
     * 보낸 지 5초가 지났는데도 클라이언트가 못 받은 채팅만 돌려준다. 방금 보낸 채팅은 웹소켓으로 곧 도착하므로
     * 중복해서 싣지 않는다. 클라이언트는 이미 받은 채팅 id를 기억해 중복을 걸러 낸다.
     */
    private List<ChatMessageResponse> readLateChats(final Long roomId, final String chatAfter) {
        if (chatAfter == null || chatAfter.isBlank()) {
            return List.of();
        }
        final long threshold = System.currentTimeMillis() - LATE_CHAT_MILLIS;
        return readChats(roomId, chatAfter).stream()
                .filter(chat -> chat.sentAt() <= threshold)
                .toList();
    }

    /** 웹소켓이 연결될 때 놓친 채팅을 이어주는 데 쓴다. chatAfter가 없으면 최근 채팅을 돌려준다. */
    public List<ChatMessageResponse> readChatsAfter(final Long roomId, final String chatAfter) {
        return readChats(roomId, chatAfter);
    }

    private List<ChatMessageResponse> readChats(final Long roomId, final String chatAfter) {
        final String streamKey = CHAT_KEY_PREFIX + roomId;
        final List<MapRecord<String, Object, Object>> records;
        if (chatAfter == null || chatAfter.isBlank()) {
            final List<MapRecord<String, Object, Object>> reversed = redisTemplate.opsForStream()
                    .reverseRange(streamKey, Range.unbounded(), Limit.limit().count(CHAT_FETCH_LIMIT));
            if (reversed == null || reversed.isEmpty()) {
                return List.of();
            }
            records = new ArrayList<>(reversed);
            Collections.reverse(records);
        } else {
            records = redisTemplate.opsForStream().range(
                    streamKey,
                    Range.from(Range.Bound.exclusive(chatAfter)).to(Range.Bound.unbounded()),
                    Limit.limit().count(CHAT_FETCH_LIMIT)
            );
        }
        if (records == null || records.isEmpty()) {
            return List.of();
        }
        return records.stream()
                .map(record -> {
                    final Map<Object, Object> val = record.getValue();
                    return new ChatMessageResponse(
                            record.getId().getValue(),
                            Long.parseLong(String.valueOf(val.get("memberId"))),
                            String.valueOf(val.get("name")),
                            String.valueOf(val.get("text")),
                            Long.parseLong(String.valueOf(val.get("sentAt")))
                    );
                })
                .toList();
    }

    private String serialize(final PresenceEntry entry) {
        try {
            return objectMapper.writeValueAsString(entry);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Presence 직렬화 실패", e);
        }
    }

    private PresenceEntry deserialize(final String raw) {
        try {
            return objectMapper.readValue(raw, PresenceEntry.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Presence 역직렬화 실패", e);
        }
    }

    private record SeatResolution(Integer seat, boolean taken) {

    }

    private record PresenceEntry(
            Integer seat,
            String status,
            long ts,
            Long subjectId,
            String subjectColor,
            String name,
            String character,
            PlanBadge plan,
            List<String> books
    ) {

    }

    private record HeartbeatStateResult(
            Map<Long, PresenceEntry> members,
            boolean seatTaken,
            boolean firstEntry
    ) {

    }
}
