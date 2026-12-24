package com.example.myapplication.features.chat;

import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;

import com.example.myapplication.R;
import com.example.myapplication.core.util.ScreenUiHelper;
import com.example.myapplication.features.chat.data.ChatLogic;
import com.example.myapplication.features.chat.data.ChatRepository;
import com.example.myapplication.features.notification.NotificationDisplayUtil;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;

import java.util.List;

public class ChatRoomActivity extends AppCompatActivity {

    public static final String EXTRA_CONVERSATION_ID = "EXTRA_CONVERSATION_ID";
    public static final String EXTRA_CONVERSATION_TITLE = "EXTRA_CONVERSATION_TITLE";

    private final ChatRepository repository = new ChatRepository();
    private String conversationId;
    private ChatMessagePanel panel;
    private boolean started;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScreenUiHelper.enableEdgeToEdge(this, false);
        setContentView(R.layout.activity_chat_room);
        ScreenUiHelper.applyBottomInset(findViewById(R.id.rootChatRoom));
        ScreenUiHelper.applyTopInset(findViewById(R.id.appBarChatRoom));

        MaterialToolbar toolbar = findViewById(R.id.toolbarChatRoom);
        ScreenUiHelper.setupBackToolbar(this, (Toolbar) toolbar, "");
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayShowTitleEnabled(false);
        }

        conversationId = getIntent().getStringExtra(EXTRA_CONVERSATION_ID);
        setHeader(getIntent().getStringExtra(EXTRA_CONVERSATION_TITLE), null);

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null || conversationId == null || conversationId.trim().isEmpty()) {
            closeWith(R.string.chat_invalid_conversation);
            return;
        }

        NotificationDisplayUtil.requestPermissionIfNeeded(this);
        repository.openSession(this, user, this::loadConversation, e -> {
            Toast.makeText(this, ChatRepository.describeError(this, e), Toast.LENGTH_LONG).show();
            finish();
        });
    }

    private void loadConversation(@NonNull ChatRepository.Session session) {
        if (isDestroyed()) {
            return;
        }
        repository.conversations(session.tenantId).document(conversationId).get()
                .addOnSuccessListener(this, doc -> {
                    if (!doc.exists()) {
                        closeWith(R.string.chat_invalid_conversation);
                        return;
                    }
                    showHeader(session, doc);
                    joinAndOpen(session, doc);
                })
                .addOnFailureListener(this, e -> closeWith(R.string.chat_send_not_allowed));
    }

    private void joinAndOpen(ChatRepository.Session session, DocumentSnapshot doc) {
        String type = doc.getString("type");
        List<String> participants = ChatRepository.participantsOf(doc);
        if (participants.contains(session.uid)) {
            openPanel(session);
            return;
        }
        if (ChatLogic.TYPE_PRIVATE.equals(type)) {
            closeWith(R.string.chat_send_not_allowed);
            return;
        }
        // Người mới vào nhóm: tự thêm mình trước khi đọc tin nhắn.
        participants.add(session.uid);
        repository.ensureConversation(session, conversationId, String.valueOf(type), doc.getString("roomId"),
                participants, String.valueOf(doc.getString("displayName")),
                id -> openPanel(session),
                e -> closeWith(R.string.chat_send_not_allowed));
    }

    private void openPanel(ChatRepository.Session session) {
        if (isDestroyed()) {
            return;
        }
        panel = new ChatMessagePanel(this, repository, session,
                findViewById(R.id.rvMessages),
                findViewById(R.id.etMessage),
                findViewById(R.id.btnSendMessage),
                findViewById(R.id.tvMessagesEmpty));
        panel.open(conversationId);
        if (started) {
            panel.onStart();
        }
    }

    private void showHeader(ChatRepository.Session session, DocumentSnapshot doc) {
        String type = doc.getString("type");
        if (ChatLogic.TYPE_HOUSE.equals(type)) {
            setHeader(getString(R.string.chat_house), null);
        } else if (ChatLogic.TYPE_ROOM.equals(type)) {
            String roomId = doc.getString("roomId");
            String number = session.directory.knownRoomNumber(roomId);
            setHeader(number != null ? getString(R.string.chat_room_with_id, number) : doc.getString("displayName"),
                    getString(R.string.chat_room));
        } else {
            for (String participant : ChatRepository.participantsOf(doc)) {
                if (!participant.equals(session.uid)) {
                    setHeader(session.directory.displayName(this, participant), getString(R.string.chat_private));
                    return;
                }
            }
        }
    }

    private void setHeader(@Nullable String title, @Nullable String subtitle) {
        TextView line1 = findViewById(R.id.tvChatTitleLine1);
        TextView line2 = findViewById(R.id.tvChatTitleLine2);
        line1.setText(title == null || title.trim().isEmpty() ? getString(R.string.chat_hub_title) : title.trim());
        line2.setText(subtitle == null ? "" : subtitle);
        line2.setVisibility(subtitle == null ? View.GONE : View.VISIBLE);
    }

    private void closeWith(int messageRes) {
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (panel != null) {
            panel.onStart();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        if (panel != null) {
            panel.onStop();
        }
        super.onStop();
    }
}
