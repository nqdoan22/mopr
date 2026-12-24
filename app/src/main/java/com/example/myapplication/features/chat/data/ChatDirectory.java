package com.example.myapplication.features.chat.data;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.myapplication.R;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Danh bạ của một khu trọ: ai là ai, ở phòng nào. */
public final class ChatDirectory {

    public final List<ChatLogic.Member> members = new ArrayList<>();
    final Map<String, String> profileNames = new HashMap<>();
    final Map<String, String> contractNames = new HashMap<>();
    final Map<String, String> roomNumbers = new HashMap<>();
    @Nullable
    String ownerUid;

    @Nullable
    public String ownerUid() {
        return ownerUid;
    }

    /** Không bao giờ trả về uid thô cho người dùng. */
    @NonNull
    public String displayName(@NonNull Context context, @Nullable String uid) {
        String name = profileNames.get(uid);
        if (name == null) {
            name = contractNames.get(uid);
        }
        if (name != null) {
            return name;
        }
        if (uid != null && uid.equals(ownerUid)) {
            return context.getString(R.string.chat_name_landlord);
        }
        for (ChatLogic.Member member : members) {
            if (member.uid.equals(uid) && !member.roomId.isEmpty()) {
                return context.getString(R.string.chat_name_room_guest, roomNumber(member.roomId));
            }
        }
        return context.getString(R.string.chat_name_member);
    }

    @NonNull
    public String roomNumber(@NonNull String roomId) {
        String number = roomNumbers.get(roomId);
        return number != null ? number : roomId;
    }

    @Nullable
    public String knownRoomNumber(@Nullable String roomId) {
        return roomNumbers.get(roomId);
    }

    @NonNull
    public List<String> roomIds() {
        return new ArrayList<>(roomNumbers.keySet());
    }
}
