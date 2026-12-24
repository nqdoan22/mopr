package com.example.myapplication.features.chat.data;

import android.content.Context;
import android.util.Log;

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
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.QuerySnapshot;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Toàn bộ truy cập Firestore của chat trong phạm vi một khu trọ. */
public class ChatRepository {

    private static final String TAG = "ChatRepository";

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

    /** Tài khoản thật sự chưa thuộc khu trọ nào (khác với lỗi mạng hay lỗi quyền). */
    public static final class NoTenantException extends Exception {
        NoTenantException(@NonNull String message) {
            super(message);
        }
    }

    /**
     * Nạp ngữ cảnh chat. Thử lần lượt khu trọ đang lưu trên máy, trong hồ sơ, rồi khu trọ do
     * chính tài khoản làm chủ; chủ trọ bị thiếu membership thì được khôi phục.
     */
    public void openSession(@NonNull Context context,
            @NonNull FirebaseUser user,
            @NonNull Callback<Session> onReady,
            @NonNull Callback<Exception> onError) {
        TenantSession.init(context);
        Context appContext = context.getApplicationContext();

        db.collection("users").document(user.getUid()).get().addOnCompleteListener(userTask -> {
            DocumentSnapshot userDoc = userTask.isSuccessful() ? userTask.getResult() : null;
            List<String> candidates = new ArrayList<>();
            addCandidate(candidates, TenantSession.getActiveTenantId());
            if (userDoc != null) {
                addCandidate(candidates, userDoc.getString("activeTenantId"));
            }
            boolean owner = userDoc != null && "OWNER".equalsIgnoreCase(trim(userDoc.getString("primaryRole")));
            Attempt attempt = new Attempt(appContext, user, resolveOwnName(user, userDoc), owner,
                    candidates, onReady, onError);
            tryCandidate(attempt, 0);
        });
    }

    private static final class Attempt {
        final Context context;
        final FirebaseUser user;
        final String userName;
        final boolean owner;
        final List<String> candidates;
        final Callback<Session> onReady;
        final Callback<Exception> onError;
        boolean searchedOwned;

        Attempt(Context context, FirebaseUser user, String userName, boolean owner, List<String> candidates,
                Callback<Session> onReady, Callback<Exception> onError) {
            this.context = context;
            this.user = user;
            this.userName = userName;
            this.owner = owner;
            this.candidates = candidates;
            this.onReady = onReady;
            this.onError = onError;
        }
    }

    private void tryCandidate(Attempt attempt, int index) {
        if (index >= attempt.candidates.size()) {
            searchOwnedTenant(attempt);
            return;
        }
        String tenantId = attempt.candidates.get(index);
        DocumentReference member = tenant(tenantId).collection("members").document(attempt.user.getUid());
        member.get().addOnCompleteListener(task -> {
            if (task.isSuccessful() && task.getResult().exists()) {
                useTenant(attempt, tenantId, task.getResult());
                return;
            }
            if (!task.isSuccessful() && !isPermissionDenied(task.getException())) {
                attempt.onError.onResult(task.getException());
                return;
            }
            Log.w(TAG, "Không có membership tại " + member.getPath(), task.getException());
            if (!attempt.owner) {
                tryCandidate(attempt, index + 1);
                return;
            }
            // Rules chỉ cho tạo membership OWNER khi tenants/{id}.ownerUid đúng là tài khoản này.
            member.set(ownerMembership(attempt.user.getUid()))
                    .continueWithTask(write -> {
                        if (!write.isSuccessful()) {
                            return Tasks.forException(write.getException());
                        }
                        return member.get();
                    })
                    .addOnSuccessListener(doc -> useTenant(attempt, tenantId, doc))
                    .addOnFailureListener(e -> {
                        Log.w(TAG, "Không khôi phục được membership tại " + member.getPath(), e);
                        tryCandidate(attempt, index + 1);
                    });
        });
    }

    private void searchOwnedTenant(Attempt attempt) {
        NoTenantException none = new NoTenantException("Không tìm thấy khu trọ cho uid " + attempt.user.getUid()
                + ", đã thử " + attempt.candidates);
        if (attempt.searchedOwned) {
            attempt.onError.onResult(none);
            return;
        }
        attempt.searchedOwned = true;
        db.collection("tenants").whereEqualTo("ownerUid", attempt.user.getUid()).limit(1).get()
                .addOnSuccessListener(qs -> {
                    if (qs.isEmpty() || attempt.candidates.contains(qs.getDocuments().get(0).getId())) {
                        attempt.onError.onResult(none);
                        return;
                    }
                    attempt.candidates.add(qs.getDocuments().get(0).getId());
                    tryCandidate(attempt, attempt.candidates.size() - 1);
                })
                .addOnFailureListener(e -> attempt.onError.onResult(none));
    }

    private void useTenant(Attempt attempt, String tenantId, DocumentSnapshot memberDoc) {
        TenantSession.setActiveTenantId(attempt.context, tenantId);
        String uid = attempt.user.getUid();
        Session session = new Session(tenantId, uid, trim(memberDoc.getString("role")),
                trim(memberDoc.getString("roomId")), attempt.userName, new ChatDirectory());
        if (attempt.userName != null) {
            publishProfile(tenantId, uid, attempt.userName);
        }
        loadDirectory(session, () -> attempt.onReady.onResult(session));
    }

    private static Map<String, Object> ownerMembership(String uid) {
        Timestamp now = Timestamp.now();
        Map<String, Object> member = new HashMap<>();
        member.put("uid", uid);
        member.put("role", "OWNER");
        member.put("status", "ACTIVE");
        member.put("assignedHouseIds", new ArrayList<String>());
        member.put("assignedRoomIds", new ArrayList<String>());
        member.put("createdAt", now);
        member.put("updatedAt", now);
        return member;
    }

    private static void addCandidate(List<String> candidates, @Nullable String tenantId) {
        String safe = trim(tenantId);
        if (!safe.isEmpty() && !candidates.contains(safe)) {
            candidates.add(safe);
        }
    }

    private static boolean isPermissionDenied(@Nullable Exception e) {
        return e instanceof FirebaseFirestoreException
                && ((FirebaseFirestoreException) e).getCode() == FirebaseFirestoreException.Code.PERMISSION_DENIED;
    }

    /** Thông báo cho người dùng, kèm mã lỗi để còn lần ra nguyên nhân. */
    @NonNull
    public static String describeError(@NonNull Context context, @NonNull Exception e) {
        Log.w(TAG, "Không mở được chat", e);
        if (e instanceof NoTenantException) {
            return context.getString(R.string.no_active_tenant);
        }
        String message = context.getString(R.string.chat_load_failed);
        return e instanceof FirebaseFirestoreException
                ? message + " (" + ((FirebaseFirestoreException) e).getCode() + ")"
                : message;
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

    /** Nạp lại thành viên trước khi ghi đè participantIds, tránh dùng danh sách đã cũ. */
    public void refreshMembers(@NonNull Session session, @NonNull Runnable onDone) {
        loadMembers(session.tenantId, session.directory).addOnCompleteListener(task -> onDone.run());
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
