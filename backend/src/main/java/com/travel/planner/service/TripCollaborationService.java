package com.travel.planner.service;

import com.travel.planner.exception.ResourceNotFoundException;
import com.travel.planner.exception.UnauthorizedException;
import com.travel.planner.repository.TripRepository;
import com.travel.planner.security.AuthService;
import com.travel.planner.security.CurrentUser;
import com.travel.planner.security.ForbiddenException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 多人同行协作服务：生成/刷新邀请码、凭邀请码加入、查看与移除成员。 */
@Service
public class TripCollaborationService {

    private static final int MAX_TRIP_MEMBERS = 20;

    private final JdbcTemplate jdbc;
    private final TripRepository tripRepository;
    private final CurrentUser currentUser;
    private final AuthService authService;

    public TripCollaborationService(JdbcTemplate jdbc,
                                    TripRepository tripRepository,
                                    CurrentUser currentUser,
                                    AuthService authService) {
        this.jdbc = jdbc;
        this.tripRepository = tripRepository;
        this.currentUser = currentUser;
        this.authService = authService;
    }

    public Map<String, Object> listMembers(String tripId) {
        long uid = requireUserId();
        tripRepository.findOwned(tripId, uid)
                .orElseThrow(() -> tripRepository.existsById(tripId)
                        ? new ForbiddenException("无权访问该行程")
                        : new ResourceNotFoundException("行程不存在"));

        Map<String, Object> ownerRow = jdbc.queryForMap(
                "SELECT t.owner_id AS \"ownerId\", t.collab_invite_token AS \"inviteToken\", " +
                        "u.username, COALESCE(NULLIF(u.nickname, ''), u.username) AS \"displayName\" " +
                        "FROM trip t JOIN app_user u ON u.id = t.owner_id WHERE t.id = ?",
                tripId
        );
        long ownerId = ((Number) ownerRow.get("ownerId")).longValue();
        boolean isOwner = ownerId == uid;

        List<Map<String, Object>> members = new ArrayList<>();
        Map<String, Object> owner = new LinkedHashMap<>();
        owner.put("userId", ownerId);
        owner.put("username", ownerRow.get("username"));
        owner.put("displayName", ownerRow.get("displayName"));
        owner.put("role", "OWNER");
        members.add(owner);

        List<Map<String, Object>> collabs = jdbc.queryForList(
                "SELECT m.user_id AS \"userId\", u.username, COALESCE(NULLIF(u.nickname, ''), u.username) AS \"displayName\", " +
                        "m.role, m.joined_at AS \"joinedAt\" " +
                        "FROM trip_member m JOIN app_user u ON u.id = m.user_id WHERE m.trip_id = ? ORDER BY m.joined_at ASC",
                tripId
        );
        members.addAll(collabs);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tripId", tripId);
        out.put("isOwner", isOwner);
        out.put("inviteToken", isOwner && ownerRow.get("inviteToken") != null ? String.valueOf(ownerRow.get("inviteToken")) : "");
        out.put("members", members);
        return out;
    }

    public Map<String, Object> issueInvite(String tripId) {
        long uid = requireUserId();
        Long ownerId = jdbc.query("SELECT owner_id FROM trip WHERE id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, tripId);
        if (ownerId == null) {
            throw new ResourceNotFoundException("行程不存在");
        }
        if (ownerId != uid) {
            throw new ForbiddenException("仅行程创建者可生成协作邀请链接");
        }
        String token = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        jdbc.update("UPDATE trip SET collab_invite_token = ? WHERE id = ?", token, tripId);
        return Map.of("tripId", tripId, "inviteToken", token);
    }

    /** 撤销协作邀请链接（仅行程创建者可操作）。 */
    public Map<String, Object> revokeInvite(String tripId) {
        long uid = requireUserId();
        Long ownerId = jdbc.query("SELECT owner_id FROM trip WHERE id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, tripId);
        if (ownerId == null) {
            throw new ResourceNotFoundException("行程不存在");
        }
        if (ownerId != uid) {
            throw new ForbiddenException("仅行程创建者可撤销协作邀请链接");
        }
        jdbc.update("UPDATE trip SET collab_invite_token = NULL WHERE id = ?", tripId);
        return Map.of("tripId", tripId, "revoked", true);
    }

    public Map<String, Object> joinByToken(String inviteToken) {
        long uid = requireUserId();
        if (inviteToken == null || inviteToken.isBlank()) {
            throw new IllegalArgumentException("邀请链接无效");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, owner_id, title, destination FROM trip WHERE collab_invite_token = ?",
                inviteToken.trim()
        );
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("邀请链接不存在或已失效");
        }
        Map<String, Object> trip = rows.get(0);
        String tripId = String.valueOf(trip.get("id"));
        long ownerId = ((Number) trip.get("owner_id")).longValue();
        boolean alreadyMember = ownerId == uid;
        if (!alreadyMember) {
            Integer existingCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM trip_member WHERE trip_id = ?",
                    Integer.class, tripId);
            if (existingCount != null && existingCount + 1 >= MAX_TRIP_MEMBERS) {
                Integer isAlreadyIn = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM trip_member WHERE trip_id = ? AND user_id = ?",
                        Integer.class, tripId, uid);
                if (isAlreadyIn == null || isAlreadyIn == 0) {
                    throw new IllegalArgumentException("该行程协作成员已达上限（" + MAX_TRIP_MEMBERS + " 人）");
                }
            }
            int inserted = jdbc.update(
                    "INSERT INTO trip_member (trip_id, user_id, role) VALUES (?, ?, 'EDITOR') ON CONFLICT (trip_id, user_id) DO NOTHING",
                    tripId, uid
            );
            alreadyMember = inserted == 0;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tripId", tripId);
        out.put("title", trip.get("title") == null ? "" : trip.get("title"));
        out.put("destination", trip.get("destination") == null ? "" : trip.get("destination"));
        out.put("alreadyMember", alreadyMember);
        return out;
    }

    public Map<String, Object> removeMember(String tripId, long memberUserId) {
        long uid = requireUserId();
        Long ownerId = jdbc.query("SELECT owner_id FROM trip WHERE id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, tripId);
        if (ownerId == null) {
            throw new ResourceNotFoundException("行程不存在");
        }
        if (ownerId != uid && memberUserId != uid) {
            throw new ForbiddenException("无权移除其他协作成员");
        }
        if (memberUserId == ownerId) {
            throw new IllegalArgumentException("不能移除行程创建者");
        }
        int n = jdbc.update("DELETE FROM trip_member WHERE trip_id = ? AND user_id = ?", tripId, memberUserId);
        return Map.of("ok", n > 0, "tripId", tripId, "userId", memberUserId);
    }

    private long requireUserId() {
        String u = currentUser.username().orElseThrow(() -> new UnauthorizedException("请先登录"));
        return authService.userId(u);
    }
}
