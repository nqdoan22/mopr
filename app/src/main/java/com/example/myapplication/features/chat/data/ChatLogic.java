package com.example.myapplication.features.chat.data;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Quy tắc nghiệp vụ của chat, không phụ thuộc Android/Firebase để kiểm thử được. */
public final class ChatLogic {

    public static final String TYPE_HOUSE = "HOUSE";
    public static final String TYPE_ROOM = "ROOM";
    public static final String TYPE_PRIVATE = "PRIVATE";
    public static final int MAX_MESSAGE_LENGTH = 1000;

    /** Thành viên đang hoạt động của một khu trọ. */
    public static final class Member {
        public final String uid;
        public final String role;
        public final String roomId;

        public Member(@NonNull String uid, @Nullable String role, @Nullable String roomId) {
            this.uid = uid;
            this.role = role == null ? "" : role.trim();
            this.roomId = roomId == null ? "" : roomId.trim();
        }

        public boolean isManager() {
            return "OWNER".equalsIgnoreCase(role) || "STAFF".equalsIgnoreCase(role);
        }
    }

    private ChatLogic() {
    }

    @NonNull
    public static String houseConversationId(@NonNull String tenantId) {
        return "house_" + tenantId;
    }

    @NonNull
    public static String roomConversationId(@NonNull String roomId) {
        return "room_" + roomId;
    }

    /** Thứ tự cố định để hai phía cùng ra một id. */
    @NonNull
    public static List<String> privateParticipants(@NonNull String uidA, @NonNull String uidB) {
        List<String> pair = new ArrayList<>(Arrays.asList(uidA, uidB));
        Collections.sort(pair);
        return pair;
    }

    @NonNull
    public static String privateConversationId(@NonNull String uidA, @NonNull String uidB) {
        List<String> pair = privateParticipants(uidA, uidB);
        return "private_" + pair.get(0) + "_" + pair.get(1);
    }

    @NonNull
    public static List<String> houseParticipants(@NonNull List<Member> members, @Nullable String ownerUid) {
        Set<String> result = new LinkedHashSet<>();
        addIfPresent(result, ownerUid);
        for (Member member : members) {
            addIfPresent(result, member.uid);
        }
        return sorted(result);
    }

    @NonNull
    public static List<String> roomParticipants(@NonNull List<Member> members,
            @Nullable String ownerUid,
            @NonNull String roomId) {
        Set<String> result = new LinkedHashSet<>();
        addIfPresent(result, ownerUid);
        for (Member member : members) {
            if (member.isManager() || roomId.equals(member.roomId)) {
                addIfPresent(result, member.uid);
            }
        }
        return sorted(result);
    }

    /** Người nhận thông báo: chỉ những người vẫn còn quyền xem cuộc trò chuyện. */
    @NonNull
    public static List<String> notificationRecipients(@NonNull String type,
            @Nullable String roomId,
            @NonNull List<String> participantIds,
            @NonNull List<Member> activeMembers,
            @Nullable String ownerUid,
            @NonNull String senderId) {
        List<String> allowed;
        if (TYPE_HOUSE.equals(type)) {
            allowed = houseParticipants(activeMembers, ownerUid);
        } else if (TYPE_ROOM.equals(type) && roomId != null) {
            allowed = roomParticipants(activeMembers, ownerUid, roomId);
        } else {
            allowed = participantIds;
        }

        List<String> result = new ArrayList<>();
        for (String participant : participantIds) {
            if (!senderId.equals(participant) && allowed.contains(participant)) {
                result.add(participant);
            }
        }
        return result;
    }

    public static boolean sameParticipants(@NonNull List<String> left, @NonNull List<String> right) {
        return new HashSet<>(left).equals(new HashSet<>(right));
    }

    private static void addIfPresent(Set<String> target, @Nullable String uid) {
        if (uid != null && !uid.trim().isEmpty()) {
            target.add(uid.trim());
        }
    }

    private static List<String> sorted(Set<String> values) {
        List<String> list = new ArrayList<>(values);
        Collections.sort(list);
        return list;
    }
}
