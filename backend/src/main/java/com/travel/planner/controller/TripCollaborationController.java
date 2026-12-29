package com.travel.planner.controller;

import com.travel.planner.service.TripCollaborationService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 多人同行协作接口：成员列表、生成邀请码、凭码加入、移除/退出。 */
@RestController
public class TripCollaborationController {

    private final TripCollaborationService collaborationService;

    public TripCollaborationController(TripCollaborationService collaborationService) {
        this.collaborationService = collaborationService;
    }

    @GetMapping("/api/trips/{tripId}/members")
    public Map<String, Object> members(@PathVariable String tripId) {
        return collaborationService.listMembers(tripId);
    }

    @PostMapping("/api/trips/{tripId}/invite")
    public Map<String, Object> invite(@PathVariable String tripId) {
        return collaborationService.issueInvite(tripId);
    }

    @DeleteMapping("/api/trips/{tripId}/invite")
    public Map<String, Object> revokeInvite(@PathVariable String tripId) {
        return collaborationService.revokeInvite(tripId);
    }

    @PostMapping("/api/trips/join/{inviteToken}")
    public Map<String, Object> join(@PathVariable String inviteToken) {
        return collaborationService.joinByToken(inviteToken);
    }

    @DeleteMapping("/api/trips/{tripId}/members/{memberUserId}")
    public Map<String, Object> remove(@PathVariable String tripId, @PathVariable long memberUserId) {
        return collaborationService.removeMember(tripId, memberUserId);
    }
}
