package com.example.myapplication.features.chat;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.myapplication.R;
import com.example.myapplication.core.util.ScreenUiHelper;
import com.example.myapplication.features.chat.data.ChatLogic;
import com.example.myapplication.features.chat.data.ChatRepository;
import com.example.myapplication.features.chat.model.ChatConversation;
import com.example.myapplication.features.notification.NotificationDisplayUtil;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputEditText;
import com.google.firebase.Timestamp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.ListenerRegistration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Chủ/nhân viên: danh sách cuộc trò chuyện theo 3 tab.
 * Khách thuê: chat nhúng với cả nhà, phòng mình và chủ trọ.
 */
public class ChatHubActivity extends AppCompatActivity {

    private static final String STATE_SELECTED_TAB = "chat_hub_selected_tab";
    public static final String EXTRA_USE_TENANT_HEADER = "USE_TENANT_HEADER";
    public static final String EXTRA_INITIAL_TAB = "INITIAL_TAB";
    public static final String EXTRA_FOCUS_MESSAGE_INPUT = "FOCUS_MESSAGE_INPUT";

    public static final int TAB_HOUSE = 0;
    public static final int TAB_ROOM = 1;
    public static final int TAB_PRIVATE = 2;

    private final ChatRepository repository = new ChatRepository();
    private final List<ChatConversation> latestConversations = new ArrayList<>();
    private final Map<String, Integer> unreadByConversation = new HashMap<>();
    private final Set<String> syncedRoomIds = new HashSet<>();

    private ChatRepository.Session session;
    private ChatConversationAdapter adapter;
    private ChatMessagePanel inlinePanel;
    private ListenerRegistration conversationListener;
    private ListenerRegistration unreadListener;

    private TabLayout tabs;
    private RecyclerView conversationList;
    private View inlineLayout;
    private TextView emptyView;
    private FloatingActionButton fab;

    private int selectedTab;
    private boolean shouldFocusMessageInput;
    private boolean started;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        shouldFocusMessageInput = getIntent().getBooleanExtra(EXTRA_FOCUS_MESSAGE_INPUT, false);
        selectedTab = savedInstanceState != null
                ? savedInstanceState.getInt(STATE_SELECTED_TAB, TAB_HOUSE)
                : getIntent().getIntExtra(EXTRA_INITIAL_TAB, TAB_HOUSE);
        if (selectedTab < TAB_HOUSE || selectedTab > TAB_PRIVATE) {
            selectedTab = TAB_HOUSE;
        }

        ScreenUiHelper.enableEdgeToEdge(this, false);
        setContentView(R.layout.activity_chat_hub);
        ScreenUiHelper.applyBottomInset(findViewById(R.id.rootChatHub));
        ScreenUiHelper.applyTopInset(findViewById(R.id.appBarChatHub));

        MaterialToolbar toolbar = findViewById(R.id.toolbarChatHub);
        ScreenUiHelper.setupBackToolbar(this, (Toolbar) toolbar, getString(R.string.chat_hub_title));

        tabs = findViewById(R.id.tabChatType);
        conversationList = findViewById(R.id.rvConversations);
        inlineLayout = findViewById(R.id.layoutTenantInlineChat);
        emptyView = findViewById(R.id.tvConversationsEmpty);
        fab = findViewById(R.id.fabOwnerNewConversation);
        conversationList.setLayoutManager(new LinearLayoutManager(this));
        adapter = new ChatConversationAdapter(this::openConversation);
        conversationList.setAdapter(adapter);
        fab.setOnClickListener(v -> openCreateFlow());

        if (getIntent().getBooleanExtra(EXTRA_USE_TENANT_HEADER, false)) {
            applyTenantHeader(toolbar);
        }

        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            closeWithNoTenant();
            return;
        }

        NotificationDisplayUtil.requestPermissionIfNeeded(this);
        repository.openSession(this, user, this::onSessionReady, e -> {
            Toast.makeText(this, ChatRepository.describeError(this, e), Toast.LENGTH_LONG).show();
            finish();
        });
    }

    private void applyTenantHeader(MaterialToolbar toolbar) {
        findViewById(R.id.appBarChatHub).setBackgroundResource(R.drawable.bg_tenant_header_teal);
        toolbar.setBackgroundResource(R.drawable.bg_tenant_header_teal);
        tabs.setBackgroundResource(R.drawable.bg_tenant_header_teal);
        fab.setBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#00796B")));
    }

    private void closeWithNoTenant() {
        Toast.makeText(this, getString(R.string.no_active_tenant), Toast.LENGTH_SHORT).show();
        finish();
    }

    private void onSessionReady(@NonNull ChatRepository.Session ready) {
        if (isDestroyed()) {
            return;
        }
        session = ready;
        inlinePanel = new ChatMessagePanel(this, repository, session,
                findViewById(R.id.rvTenantInlineMessages),
                findViewById(R.id.etTenantInlineMessage),
                findViewById(R.id.btnTenantInlineSend),
                findViewById(R.id.tvTenantInlineEmpty));
        if (started) {
            inlinePanel.onStart();
        }

        setupTabs();
        observeConversations();
        if (session.isManager()) {
            // Nhóm cả nhà luôn có sẵn trong danh sách của chủ trọ.
            ensureHouse(id -> {
            });
        }
    }

    private void setupTabs() {
        tabs.removeAllTabs();
        tabs.addTab(tabs.newTab().setText(R.string.chat_tab_house), false);
        tabs.addTab(tabs.newTab().setText(R.string.chat_tab_room), false);
        tabs.addTab(tabs.newTab().setText(session.isManager()
                ? R.string.chat_tab_guest
                : R.string.chat_tab_landlord), false);
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                selectedTab = tab.getPosition();
                showTab();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
                showTab();
            }
        });
        TabLayout.Tab initial = tabs.getTabAt(selectedTab);
        if (initial != null) {
            initial.select();
        }
    }

    private void showTab() {
        if (session.isManager()) {
            showList();
            fab.setVisibility(selectedTab == TAB_HOUSE ? View.GONE : View.VISIBLE);
            return;
        }

        fab.setVisibility(View.GONE);
        if (selectedTab == TAB_PRIVATE && hasExtraPrivateChats()) {
            // Ngoài chủ trọ còn có người khác nhắn riêng: phải hiện danh sách để mở được.
            showList();
            if (ownerUid() != null) {
                ensurePrivate(ownerUid(), id -> {
                });
            }
            return;
        }

        conversationList.setVisibility(View.GONE);
        emptyView.setVisibility(View.GONE);
        inlineLayout.setVisibility(View.VISIBLE);
        inlinePanel.close();

        int requestedTab = selectedTab;
        ChatRepository.Callback<String> open = id -> {
            if (isDestroyed() || requestedTab != selectedTab) {
                return;
            }
            inlinePanel.open(id);
            focusMessageInputIfNeeded();
        };

        if (selectedTab == TAB_HOUSE) {
            ensureHouse(open);
        } else if (selectedTab == TAB_ROOM) {
            if (session.roomId.isEmpty()) {
                showError(R.string.chat_no_room_found);
                return;
            }
            ensureRoom(session.roomId, open);
        } else {
            String owner = ownerUid();
            if (owner == null || owner.equals(session.uid)) {
                showError(R.string.chat_no_private_target);
                return;
            }
            ensurePrivate(owner, open);
        }
    }

    private void showList() {
        inlinePanel.close();
        inlineLayout.setVisibility(View.GONE);
        conversationList.setVisibility(View.VISIBLE);
        renderList();
    }

    private String ownerUid() {
        return session.directory.ownerUid();
    }

    private boolean hasExtraPrivateChats() {
        String ownerChat = ownerUid() == null ? "" : ChatLogic.privateConversationId(session.uid, ownerUid());
        for (ChatConversation conversation : latestConversations) {
            if (ChatLogic.TYPE_PRIVATE.equals(conversation.type) && !conversation.id.equals(ownerChat)) {
                return true;
            }
        }
        return false;
    }

    private void observeConversations() {
        conversationListener = repository.conversations(session.tenantId)
                .whereArrayContains("participantIds", session.uid)
                .addSnapshotListener((snap, err) -> {
                    if (err != null) {
                        showError(R.string.chat_load_failed);
                        return;
                    }
                    if (snap == null) {
                        return;
                    }

                    boolean hadExtraPrivate = hasExtraPrivateChats();
                    latestConversations.clear();
                    for (DocumentSnapshot doc : snap.getDocuments()) {
                        ChatConversation conversation = toConversation(doc);
                        if (conversation != null) {
                            latestConversations.add(conversation);
                        }
                    }
                    syncRoomMembers();

                    if (!session.isManager() && selectedTab == TAB_PRIVATE
                            && hadExtraPrivate != hasExtraPrivateChats()) {
                        showTab();
                    } else {
                        renderList();
                    }
                    updateTabBadges();
                });

        unreadListener = repository.notifications(session.tenantId)
                .whereEqualTo("userId", session.uid)
                .whereEqualTo("isRead", false)
                .addSnapshotListener((snap, err) -> {
                    if (snap == null) {
                        return;
                    }
                    unreadByConversation.clear();
                    for (DocumentSnapshot doc : snap.getDocuments()) {
                        String id = doc.getString("conversationId");
                        if (id != null && !id.isEmpty()) {
                            Integer current = unreadByConversation.get(id);
                            unreadByConversation.put(id, current == null ? 1 : current + 1);
                        }
                    }
                    renderList();
                    updateTabBadges();
                });
    }

    /** null nếu người dùng không còn quyền xem (ví dụ đã chuyển phòng). */
    private ChatConversation toConversation(DocumentSnapshot doc) {
        String type = doc.getString("type");
        String roomId = doc.getString("roomId");
        if (type == null) {
            return null;
        }
        if (ChatLogic.TYPE_ROOM.equals(type) && !session.isManager() && !session.roomId.equals(roomId)) {
            return null;
        }

        ChatConversation c = new ChatConversation();
        c.id = doc.getId();
        c.type = type;
        c.roomId = roomId;
        c.participantIds.addAll(ChatRepository.participantsOf(doc));
        c.lastMessageAt = doc.getTimestamp("lastMessageAt");
        c.updatedAt = doc.getTimestamp("updatedAt");

        String last = doc.getString("lastMessage");
        if (last == null || last.isEmpty()) {
            c.subtitle = getString(R.string.chat_no_messages);
        } else if (session.uid.equals(doc.getString("lastSenderId"))) {
            c.subtitle = getString(R.string.chat_you_prefix, last);
        } else {
            c.subtitle = last;
        }

        if (ChatLogic.TYPE_HOUSE.equals(type)) {
            c.title = getString(R.string.chat_house);
        } else if (ChatLogic.TYPE_ROOM.equals(type)) {
            String number = session.directory.knownRoomNumber(roomId);
            String stored = doc.getString("displayName");
            c.title = number != null || stored == null
                    ? getString(R.string.chat_room_with_id, number != null ? number : roomId)
                    : stored;
        } else {
            for (String participant : c.participantIds) {
                if (!participant.equals(session.uid)) {
                    c.title = session.directory.displayName(this, participant);
                }
            }
        }
        return c;
    }

    /** Chủ/nhân viên cập nhật thành viên các nhóm phòng đã có khi khách vào hoặc rời phòng. */
    private void syncRoomMembers() {
        if (!session.isManager()) {
            return;
        }
        for (ChatConversation conversation : latestConversations) {
            if (ChatLogic.TYPE_ROOM.equals(conversation.type) && conversation.roomId != null
                    && syncedRoomIds.add(conversation.roomId)
                    && !ChatLogic.sameParticipants(conversation.participantIds,
                            ChatLogic.roomParticipants(session.directory.members, ownerUid(), conversation.roomId))) {
                ensureRoom(conversation.roomId, id -> {
                });
            }
        }
    }

    private void renderList() {
        if (session == null || conversationList.getVisibility() != View.VISIBLE) {
            return;
        }
        String typeFilter = selectedTab == TAB_HOUSE
                ? ChatLogic.TYPE_HOUSE
                : selectedTab == TAB_ROOM ? ChatLogic.TYPE_ROOM : ChatLogic.TYPE_PRIVATE;

        List<ChatConversation> rendered = new ArrayList<>();
        for (ChatConversation conversation : latestConversations) {
            if (!typeFilter.equals(conversation.type)) {
                continue;
            }
            Integer unread = unreadByConversation.get(conversation.id);
            conversation.unreadCount = unread == null ? 0 : unread;
            rendered.add(conversation);
        }
        Collections.sort(rendered, (a, b) -> Long.compare(sortTime(b), sortTime(a)));
        adapter.submit(rendered);
        emptyView.setVisibility(rendered.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private static long sortTime(ChatConversation c) {
        Timestamp time = c.lastMessageAt != null ? c.lastMessageAt : c.updatedAt;
        return time != null ? time.toDate().getTime() : 0L;
    }

    private void updateTabBadges() {
        int[] counts = new int[3];
        for (ChatConversation conversation : latestConversations) {
            Integer unread = unreadByConversation.get(conversation.id);
            if (unread == null || (inlinePanel != null && conversation.id.equals(inlinePanel.conversationId()))) {
                continue;
            }
            int position = ChatLogic.TYPE_HOUSE.equals(conversation.type)
                    ? TAB_HOUSE
                    : ChatLogic.TYPE_ROOM.equals(conversation.type) ? TAB_ROOM : TAB_PRIVATE;
            counts[position] += unread;
        }

        for (int position = 0; position < counts.length; position++) {
            TabLayout.Tab tab = tabs.getTabAt(position);
            if (tab == null) {
                continue;
            }
            if (counts[position] == 0) {
                tab.removeBadge();
                continue;
            }
            BadgeDrawable badge = tab.getOrCreateBadge();
            badge.setNumber(Math.min(99, counts[position]));
        }
    }

    private void ensureHouse(ChatRepository.Callback<String> onReady) {
        repository.ensureConversation(session,
                ChatLogic.houseConversationId(session.tenantId),
                ChatLogic.TYPE_HOUSE,
                null,
                ChatLogic.houseParticipants(session.directory.members, ownerUid()),
                getString(R.string.chat_house),
                onReady,
                e -> showError(R.string.chat_load_failed));
    }

    private void ensureRoom(String roomId, ChatRepository.Callback<String> onReady) {
        repository.ensureConversation(session,
                ChatLogic.roomConversationId(roomId),
                ChatLogic.TYPE_ROOM,
                roomId,
                ChatLogic.roomParticipants(session.directory.members, ownerUid(), roomId),
                getString(R.string.chat_room_with_id, session.directory.roomNumber(roomId)),
                onReady,
                e -> showError(R.string.chat_load_failed));
    }

    private void ensurePrivate(String otherUid, ChatRepository.Callback<String> onReady) {
        repository.ensureConversation(session,
                ChatLogic.privateConversationId(session.uid, otherUid),
                ChatLogic.TYPE_PRIVATE,
                null,
                ChatLogic.privateParticipants(session.uid, otherUid),
                getString(R.string.chat_private),
                onReady,
                e -> showError(R.string.chat_load_failed));
    }

    private void openCreateFlow() {
        if (selectedTab == TAB_ROOM) {
            pickRoom();
        } else {
            pickPrivateTarget();
        }
    }

    private void pickRoom() {
        List<String> roomIds = session.directory.roomIds();
        if (roomIds.isEmpty()) {
            showError(R.string.chat_no_room_found);
            return;
        }
        Collections.sort(roomIds, (a, b) -> session.directory.roomNumber(a)
                .compareToIgnoreCase(session.directory.roomNumber(b)));
        String[] labels = new String[roomIds.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = getString(R.string.chat_room_with_id, session.directory.roomNumber(roomIds.get(i)));
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.chat_choose_room)
                .setItems(labels, (dialog, which) -> ensureRoom(roomIds.get(which), this::openConversationById))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void pickPrivateTarget() {
        List<String> uids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (String uid : ChatLogic.houseParticipants(session.directory.members, ownerUid())) {
            if (uid.equals(session.uid)) {
                continue;
            }
            uids.add(uid);
            String label = session.directory.displayName(this, uid);
            for (ChatLogic.Member member : session.directory.members) {
                if (member.uid.equals(uid) && !member.roomId.isEmpty()) {
                    label = getString(R.string.chat_member_with_room, label,
                            session.directory.roomNumber(member.roomId));
                }
            }
            labels.add(label);
        }
        if (uids.isEmpty()) {
            showError(R.string.chat_no_private_target);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.chat_choose_private_target)
                .setItems(labels.toArray(new String[0]),
                        (dialog, which) -> ensurePrivate(uids.get(which), this::openConversationById))
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void openConversation(@NonNull ChatConversation item) {
        startRoom(item.id, item.title);
    }

    private void openConversationById(String conversationId) {
        startRoom(conversationId, null);
    }

    private void startRoom(String conversationId, String title) {
        Intent intent = new Intent(this, ChatRoomActivity.class);
        intent.putExtra(ChatRoomActivity.EXTRA_CONVERSATION_ID, conversationId);
        intent.putExtra(ChatRoomActivity.EXTRA_CONVERSATION_TITLE, title);
        startActivity(intent);
    }

    private void focusMessageInputIfNeeded() {
        if (!shouldFocusMessageInput) {
            return;
        }
        shouldFocusMessageInput = false;
        TextInputEditText input = findViewById(R.id.etTenantInlineMessage);
        input.post(() -> {
            input.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    private void showError(int messageRes) {
        if (!isFinishing()) {
            Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_SELECTED_TAB, selectedTab);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (inlinePanel != null) {
            inlinePanel.onStart();
        }
    }

    @Override
    protected void onStop() {
        started = false;
        if (inlinePanel != null) {
            inlinePanel.onStop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (conversationListener != null) {
            conversationListener.remove();
        }
        if (unreadListener != null) {
            unreadListener.remove();
        }
        super.onDestroy();
    }
}
