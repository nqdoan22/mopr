package com.example.myapplication.features.chat.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class ChatLogicTest {

    private final List<ChatLogic.Member> members = Arrays.asList(
            new ChatLogic.Member("owner", "OWNER", null),
            new ChatLogic.Member("staff", "STAFF", null),
            new ChatLogic.Member("a", "TENANT", "r1"),
            new ChatLogic.Member("b", "TENANT", "r2"));

    @Test
    public void privateConversationIdIsSameFromBothSides() {
        assertEquals("private_a_b", ChatLogic.privateConversationId("a", "b"));
        assertEquals("private_a_b", ChatLogic.privateConversationId("b", "a"));
        assertEquals(Arrays.asList("a", "b"), ChatLogic.privateParticipants("b", "a"));
    }

    @Test
    public void roomGroupHasRoomTenantsAndManagersOnly() {
        assertEquals(Arrays.asList("a", "owner", "staff"),
                ChatLogic.roomParticipants(members, "owner", "r1"));
    }

    @Test
    public void houseGroupHasEveryoneOnce() {
        assertEquals(Arrays.asList("a", "b", "owner", "staff"),
                ChatLogic.houseParticipants(members, "owner"));
    }

    @Test
    public void movedOutTenantGetsNoRoomNotification() {
        List<String> stale = Arrays.asList("a", "b", "owner");
        assertEquals(Arrays.asList("owner"),
                ChatLogic.notificationRecipients("ROOM", "r2", Arrays.asList("a", "b", "owner"),
                        members, "owner", "b"));
        assertEquals(Arrays.asList("a", "owner"),
                ChatLogic.notificationRecipients("HOUSE", null, stale, members, "owner", "b"));
    }

    @Test
    public void sameParticipantsIgnoresOrder() {
        assertTrue(ChatLogic.sameParticipants(Arrays.asList("a", "b"), Arrays.asList("b", "a")));
        assertFalse(ChatLogic.sameParticipants(Arrays.asList("a"), Arrays.asList("b", "a")));
    }
}
