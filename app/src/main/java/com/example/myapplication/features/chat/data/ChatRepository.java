package com.example.myapplication.features.chat.data;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.example.myapplication.R;
import com.example.myapplication.core.session.TenantSession;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.Timestamp;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.QuerySnapshot;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Toàn bộ truy cập Firestore của chat trong phạm vi một khu trọ. */
public class ChatRepository {

    /** Thông tin người đang đăng nhập trong khu trọ hiện tại. */
    public static final class Session {
        public final String tenantId;
        public final String uid;
        public final String role;
        public final String roomId;
        public final String userName;
        public final ChatDirectory directory;

        Session(String tenantId, String uid, String role, String roomId, String userName,
                ChatDirectory directory) {
            this.tenantId = tenantId;
            this.uid = uid;
            this.role = role;
            this.roomId = roomId;
            this.userName = userName;
            this.directory = directory;
        }

        public boolean isManager() {
            return new ChatLogic.Member(uid, role, roomId).isManager();
        }
    }

    public interface Callback<T> {
        void onResult(T value);
    }

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();

    /** Nạp ngữ cảnh chat. onError nếu tài khoản chưa thuộc khu trọ nào. */
    public void openSession(@NonNull Context context,
            @NonNull FirebaseUser user,
            @NonNull Callback<Session> onReady,
            @NonNull Callback<Exception> onError) {
        TenantSession.init(context);
        Context appContext = context.getApplicationContext();

        db.collection("users").document(user.getUid()).get().addOnCompleteListener(userTask -> {
            DocumentSnapshot userDoc = userTask.isSuccessful() ? userTask.getResult() : null;
            String tenantId = trim(TenantSession.getActiveTenantId());
            if (tenantId.isEmpty() && userDoc != null) {
                tenantId = trim(userDoc.getString("activeTenantId"));
                if (!tenantId.isEmpty()) {
                    TenantSession.setActiveTenantId(appContext, tenantId);
                }
            }
            if (tenantId.isEmpty()) {
                onError.onResult(new IllegalStateException("No active tenant"));
                return;
            }
            loadSession(tenantId, user, resolveOwnName(user, userDoc), onReady, onError);
        });
    }

    private void loadSession(String tenantId,
            FirebaseUser user,
            String userName,
            Callback<Session> onReady,
            Callback<Exception> onError) {
        String uid = user.getUid();
        tenant(tenantId).collection("members").document(uid).get()
                .addOnSuccessListener(memberDoc -> {
                    if (!memberDoc.exists()) {
                        onError.onResult(new IllegalStateException("Not a member"));
                        return;
                    }
                    String role = trim(memberDoc.getString("role"));
                    String roomId = trim(memberDoc.getString("roomId"));
                    ChatDirectory directory = new ChatDirectory();
                    Session session = new Session(tenantId, uid, role, roomId, userName, directory);
                    if (userName != null) {
                        publishProfile(tenantId, uid, userName);
                    }
                    loadDirectory(session, () -> onReady.onResult(session));
                })
                .addOnFailureListener(onError::onResult);
    }

    /** Từng nguồn được phép thất bại riêng: khi đó tên hiển thị dùng phương án dự phòng. */
    private void loadDirectory(Session session, Runnable onDone) {
        DocumentReference tenantRef = tenant(session.tenantId);
        ChatDirectory directory = session.directory;
        List<Task<?>> tasks = new ArrayList<>();

        tasks.add(tenantRef.get().addOnSuccessListener(doc -> directory.ownerUid = doc.getString("ownerUid")));
        tasks.add(loadMembers(session.tenantId, directory));
        tasks.add(tenantRef.collection("chatProfiles").get().addOnSuccessListener(qs -> {
            for (DocumentSnapshot doc : qs.getDocuments()) {
                putName(directory.profileNames, doc.getId(), doc.getString("displayName"));
            }
        }));

        if (session.isManager()) {
            tasks.add(tenantRef.collection("contractMembers").get().addOnSuccessListener(qs -> {
                for (DocumentSnapshot doc : qs.getDocuments()) {
                    putName(directory.contractNames, doc.getString("uid"), doc.getString("fullName"));
                }
            }));
            tasks.add(tenantRef.collection("rooms").get().addOnSuccessListener(qs -> {
                for (DocumentSnapshot doc : qs.getDocuments()) {
                    String number = trim(doc.getString("roomNumber"));
                    directory.roomNumbers.put(doc.getId(), number.isEmpty() ? doc.getId() : number);
                }
            }));
        } else if (!session.roomId.isEmpty()) {
            tasks.add(tenantRef.collection("rooms").document(session.roomId).get().addOnSuccessListener(doc -> {
                putName(directory.roomNumbers, doc.getId(), doc.getString("roomNumber"));
            }));
        }

        Tasks.whenAllComplete(tasks).addOnCompleteListener(done -> onDone.run());
    }

    private Task<QuerySnapshot> loadMembers(String tenantId, ChatDirectory directory) {
        return tenant(tenantId).collection("members")
                .whereEqualTo("status", "ACTIVE")
                .get()
                .addOnSuccessListener(qs -> {
                    directory.members.clear();
                    for (DocumentSnapshot doc : qs.getDocuments()) {
                        directory.members.add(new ChatLogic.Member(
                                doc.getId(), doc.getString("role"), doc.getString("roomId")));
                    }
                });
    }

    private void publishProfile(String tenantId, String uid, String userName) {
        Map<String, Object> profile = new HashMap<>();
        profile.put("uid", uid);
        profile.put("displayName", userName.length() > 100 ? userName.substring(0, 100) : userName);
        profile.put("updatedAt", Timestamp.now());
        tenant(tenantId).collection("chatProfiles").document(uid).set(profile);
    }

    public CollectionReference conversations(@NonNull String tenantId) {
        return tenant(tenantId).collection("chat_conversations");
    }

    public CollectionReference messages(@NonNull String tenantId, @NonNull String conversationId) {
        return conversations(tenantId).document(conversationId).collection("messages");
    }

    public CollectionReference notifications(@NonNull String tenantId) {
        return tenant(tenantId).collection("notifications");
    }

    /**
     * Tạo cuộc trò chuyện nếu chưa có; nếu đã có thì tham gia (khách) hoặc đồng bộ
     * danh sách người trong nhóm (chủ/nhân viên).
     */
    public void ensureConversation(@NonNull Session session,
            @NonNull String conversationId,
            @NonNull String type,
            @Nullable String roomId,
            @NonNull List<String> participants,
            @NonNull String displayName,
            @NonNull Callback<String> onReady,
            @NonNull Callback<Exception> onError) {
        DocumentReference ref = conversations(session.tenantId).document(conversationId);
        ref.get().addOnSuccessListener(doc -> {
            Task<Void> write = null;
            Timestamp now = Timestamp.now();
            if (!doc.exists()) {
                List<String> initial = new ArrayList<>(participants);
                if (!initial.contains(session.uid)) {
                    initial.add(session.uid);
                }
                Map<String, Object> payload = new HashMap<>();
                payload.put("type", type);
                payload.put("roomId", roomId);
                payload.put("participantIds", initial);
                payload.put("displayName", displayName);
                payload.put("createdAt", now);
                payload.put("createdBy", session.uid);
                payload.put("updatedAt", now);
                payload.put("lastMessage", "");
                write = ref.set(payload);
            } else if (!ChatLogic.TYPE_PRIVATE.equals(type)) {
                List<String> current = participantsOf(doc);
                if (session.isManager()) {
                    if (!participants.isEmpty() && !ChatLogic.sameParticipants(current, participants)) {
                        write = ref.update("participantIds", participants, "updatedAt", now);
                    }
                } else if (!current.contains(session.uid)) {
                    write = ref.update("participantIds", FieldValue.arrayUnion(session.uid), "updatedAt", now);
                }
            }

            if (write == null) {
                onReady.onResult(conversationId);
                return;
            }
            write.addOnSuccessListener(v -> onReady.onResult(conversationId))
                    .addOnFailureListener(onError::onResult);
        }).addOnFailureListener(onError::onResult);
    }

    /** Ghi tin nhắn; Firestore tự xếp hàng khi mất mạng. */
    public Task<Void> sendMessage(@NonNull Context context,
            @NonNull Session session,
            @NonNull String conversationId,
            @NonNull String text) {
        Context appContext = context.getApplicationContext();
        Timestamp now = Timestamp.now();
        String senderName = session.userName != null
                ? session.userName
                : session.directory.displayName(appContext, session.uid);

        Map<String, Object> message = new HashMap<>();
        message.put("senderId", session.uid);
        message.put("senderName", senderName);
        message.put("text", text);
        message.put("createdAt", now);

        Map<String, Object> update = new HashMap<>();
        update.put("lastMessage", text);
        update.put("lastSenderId", session.uid);
        update.put("lastMessageAt", now);
        update.put("updatedAt", now);

        WriteBatch batch = db.batch();
        batch.set(messages(session.tenantId, conversationId).document(), message);
        batch.update(conversations(session.tenantId).document(conversationId), update);
        return batch.commit().addOnSuccessListener(v ->
                notifyRecipients(appContext, session, conversationId, senderName, text, now));
    }

    /**
     * Mỗi thông báo ghi riêng: rules phải đọc membership của từng người nhận,
     * gộp batch sẽ vượt giới hạn truy cập khi nhóm đông.
     */
    private void notifyRecipients(Context context,
            Session session,
            String conversationId,
            String senderName,
            String text,
            Timestamp now) {
        conversations(session.tenantId).document(conversationId).get().addOnSuccessListener(doc ->
                loadMembers(session.tenantId, session.directory).addOnSuccessListener(ignored -> {
                    List<String> recipients = ChatLogic.notificationRecipients(
                            trim(doc.getString("type")),
                            doc.getString("roomId"),
                            participantsOf(doc),
                            session.directory.members,
                            session.directory.ownerUid,
                            session.uid);
                    String title = context.getString(R.string.chat_notification_title, senderName);
                    for (String recipient : recipients) {
                        Map<String, Object> payload = new HashMap<>();
                        payload.put("userId", recipient);
                        payload.put("type", "CHAT_MESSAGE");
                        payload.put("title", title);
                        payload.put("body", text);
                        payload.put("conversationId", conversationId);
                        payload.put("isRead", false);
                        payload.put("createdAt", now);
                        payload.put("senderId", session.uid);
                        payload.put("pushState", "PENDING_SERVER_DISPATCH");
                        notifications(session.tenantId).document().set(payload);
                    }
                }));
    }

    @NonNull
    @SuppressWarnings("unchecked")
    public static List<String> participantsOf(@NonNull DocumentSnapshot doc) {
        Object raw = doc.get("participantIds");
        return raw instanceof List ? new ArrayList<>((List<String>) raw) : new ArrayList<>();
    }

    private DocumentReference tenant(String tenantId) {
        return db.collection("tenants").document(tenantId);
    }

    @Nullable
    private static String resolveOwnName(FirebaseUser user, @Nullable DocumentSnapshot userDoc) {
        String name = userDoc != null ? trim(userDoc.getString("fullName")) : "";
        if (name.isEmpty()) {
            name = trim(user.getDisplayName());
        }
        if (name.isEmpty()) {
            String email = trim(user.getEmail());
            int at = email.indexOf('@');
            name = at > 0 ? email.substring(0, at) : "";
        }
        return name.isEmpty() ? null : name;
    }

    private static void putName(Map<String, String> target, @Nullable String key, @Nullable String name) {
        String safe = trim(name);
        if (key != null && !safe.isEmpty()) {
            target.put(key, safe);
        }
    }

    private static String trim(@Nullable String value) {
        return value == null ? "" : value.trim();
    }
}
