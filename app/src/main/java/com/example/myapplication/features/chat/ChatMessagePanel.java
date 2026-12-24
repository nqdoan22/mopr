package com.example.myapplication.features.chat;

import android.app.Activity;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.myapplication.R;
import com.example.myapplication.features.chat.data.ChatLogic;
import com.example.myapplication.features.chat.data.ChatRepository;
import com.example.myapplication.features.chat.model.ChatMessage;
import com.example.myapplication.features.notification.ChatForegroundState;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.firebase.Timestamp;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;
import com.google.firebase.firestore.Query;

import java.util.ArrayList;
import java.util.List;

/** Khung tin nhắn + ô nhập, dùng chung cho màn phòng chat và chat nhúng của khách thuê. */
class ChatMessagePanel {

    private static final int PAGE_SIZE = 50;

    private final Activity activity;
    private final ChatRepository repository;
    private final ChatRepository.Session session;
    private final RecyclerView recyclerView;
    private final LinearLayoutManager layoutManager;
    private final ChatMessageAdapter adapter;
    private final TextInputEditText input;
    private final MaterialButton sendButton;
    private final TextView emptyView;

    @Nullable
    private String conversationId;
    private int limit = PAGE_SIZE;
    private boolean started;
    private boolean hasMore;
    private boolean firstLoad = true;
    private ListenerRegistration messageListener;
    private ListenerRegistration unreadListener;

    ChatMessagePanel(@NonNull Activity activity,
            @NonNull ChatRepository repository,
            @NonNull ChatRepository.Session session,
            @NonNull RecyclerView recyclerView,
            @NonNull TextInputEditText input,
            @NonNull MaterialButton sendButton,
            @NonNull TextView emptyView) {
        this.activity = activity;
        this.repository = repository;
        this.session = session;
        this.recyclerView = recyclerView;
        this.input = input;
        this.sendButton = sendButton;
        this.emptyView = emptyView;

        layoutManager = new LinearLayoutManager(activity);
        layoutManager.setStackFromEnd(true);
        recyclerView.setLayoutManager(layoutManager);
        adapter = new ChatMessageAdapter(session.uid);
        recyclerView.setAdapter(adapter);

        recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                if (dy < 0 && hasMore && layoutManager.findFirstVisibleItemPosition() == 0) {
                    hasMore = false;
                    limit += PAGE_SIZE;
                    listenMessages();
                }
            }
        });
        // Giữ tin mới nhất trong tầm nhìn khi bàn phím bật lên.
        recyclerView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (b < ob && adapter.getItemCount() > 0) {
                recyclerView.post(() -> recyclerView.scrollToPosition(adapter.getItemCount() - 1));
            }
        });

        sendButton.setEnabled(false);
        sendButton.setOnClickListener(v -> send());
    }

    void open(@NonNull String id) {
        if (id.equals(conversationId)) {
            return;
        }
        close();
        conversationId = id;
        limit = PAGE_SIZE;
        firstLoad = true;
        adapter.submit(new ArrayList<>());
        emptyView.setVisibility(View.GONE);
        sendButton.setEnabled(true);
        if (started) {
            attach();
        }
    }

    void close() {
        detach();
        conversationId = null;
        sendButton.setEnabled(false);
        adapter.submit(new ArrayList<>());
    }

    @Nullable
    String conversationId() {
        return conversationId;
    }

    void onStart() {
        started = true;
        if (conversationId != null) {
            attach();
        }
    }

    void onStop() {
        started = false;
        detach();
    }

    private void attach() {
        ChatForegroundState.setActiveConversationId(conversationId);
        listenMessages();

        // Đang xem thì mọi thông báo của cuộc trò chuyện này được đánh dấu đã đọc ngay.
        unreadListener = repository.notifications(session.tenantId)
                .whereEqualTo("userId", session.uid)
                .whereEqualTo("conversationId", conversationId)
                .whereEqualTo("isRead", false)
                .addSnapshotListener((snap, err) -> {
                    if (snap == null) {
                        return;
                    }
                    for (DocumentSnapshot doc : snap.getDocuments()) {
                        doc.getReference().update("isRead", true, "readAt", Timestamp.now());
                    }
                });
    }

    private void detach() {
        if (messageListener != null) {
            messageListener.remove();
            messageListener = null;
        }
        if (unreadListener != null) {
            unreadListener.remove();
            unreadListener = null;
        }
        if (conversationId != null && conversationId.equals(ChatForegroundState.getActiveConversationId())) {
            ChatForegroundState.setActiveConversationId(null);
        }
    }

    private void listenMessages() {
        if (messageListener != null) {
            messageListener.remove();
        }
        String listeningTo = conversationId;
        if (listeningTo == null) {
            return;
        }
        messageListener = repository.messages(session.tenantId, listeningTo)
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .limitToLast(limit)
                .addSnapshotListener(MetadataChanges.INCLUDE, (snap, err) -> {
                    if (err != null) {
                        Toast.makeText(activity, R.string.chat_load_failed, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (snap == null) {
                        return;
                    }

                    List<ChatMessage> list = new ArrayList<>();
                    for (DocumentSnapshot doc : snap.getDocuments()) {
                        ChatMessage message = new ChatMessage();
                        message.id = doc.getId();
                        message.senderId = doc.getString("senderId");
                        message.senderName = doc.getString("senderName");
                        // Dữ liệu cũ từng lưu uid làm tên người gửi.
                        if (message.senderName == null || message.senderName.equals(message.senderId)) {
                            message.senderName = session.directory.displayName(activity, message.senderId);
                        }
                        message.text = doc.getString("text");
                        message.createdAt = doc.getTimestamp("createdAt");
                        message.pending = doc.getMetadata().hasPendingWrites();
                        list.add(message);
                    }

                    int last = layoutManager.findLastVisibleItemPosition();
                    boolean atBottom = last >= adapter.getItemCount() - 2;
                    String previousLastId = adapter.lastId();
                    int previousCount = adapter.getItemCount();
                    int firstVisible = layoutManager.findFirstVisibleItemPosition();

                    hasMore = list.size() >= limit;
                    adapter.submit(list);
                    emptyView.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
                    if (list.isEmpty()) {
                        return;
                    }

                    ChatMessage newest = list.get(list.size() - 1);
                    boolean isNewMessage = !newest.id.equals(previousLastId);
                    if (firstLoad || (isNewMessage && (atBottom || session.uid.equals(newest.senderId)))) {
                        recyclerView.scrollToPosition(list.size() - 1);
                    } else if (!isNewMessage && list.size() > previousCount && firstVisible >= 0) {
                        // Vừa nạp thêm tin cũ: giữ nguyên chỗ đang đọc.
                        layoutManager.scrollToPositionWithOffset(firstVisible + list.size() - previousCount, 0);
                    }
                    firstLoad = false;
                });
    }

    private void send() {
        String content = input.getText() != null ? input.getText().toString().trim() : "";
        String target = conversationId;
        if (content.isEmpty() || target == null) {
            return;
        }
        if (content.length() > ChatLogic.MAX_MESSAGE_LENGTH) {
            Toast.makeText(activity,
                    activity.getString(R.string.chat_message_too_long, ChatLogic.MAX_MESSAGE_LENGTH),
                    Toast.LENGTH_SHORT).show();
            return;
        }

        input.setText("");
        repository.sendMessage(activity, session, target, content).addOnFailureListener(e -> {
            Toast.makeText(activity, R.string.send_failed, Toast.LENGTH_SHORT).show();
            if (input.getText() == null || input.getText().length() == 0) {
                input.setText(content);
                input.setSelection(content.length());
            }
        });
    }
}
