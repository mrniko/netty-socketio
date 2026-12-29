/**
 * Copyright (c) 2012-2023 Nikita Koksharov
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.corundumstudio.socketio.namespace;

import com.corundumstudio.socketio.Configuration;
import com.corundumstudio.socketio.Transport;
import com.corundumstudio.socketio.handler.ClientHead;
import com.corundumstudio.socketio.protocol.Packet;
import com.corundumstudio.socketio.transport.NamespaceClient;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class NamespaceRoomTest {

    private final Configuration config = new Configuration();
    private final Namespace namespace = new Namespace("", config);

    private NamespaceClient client(long id) {
        ClientHead head = new ClientHead(new UUID(0, id), null, null, config.getStoreFactory(),
                null, null, Transport.WEBSOCKET, null, config, Collections.emptyMap());
        return head.addNamespaceClient(namespace);
    }

    @Test
    public void lastMemberCanRejoinAnEmptiedRoom() {
        NamespaceClient client = client(1);
        client.joinRoom("lobby");
        client.leaveRoom("lobby");
        assertTrue(namespace.getRooms().isEmpty());
        assertTrue(client.getAllRooms().isEmpty());

        client.joinRoom("lobby");
        client.joinRoom("lobby");
        assertEquals(Collections.singleton("lobby"), client.getAllRooms());
        assertEquals(1, client.getCurrentRoomSize("lobby"));
        namespace.getRoomOperations("lobby").sendEvent("joined");
        assertEquals(1, client.getBaseClient().getPacketsQueue(Transport.WEBSOCKET).size());
    }

    @Test
    public void disconnectLeavesOtherMembersAndTheirRoomViewsIntact() {
        NamespaceClient leaving = client(1);
        NamespaceClient remaining = client(2);
        namespace.onConnect(leaving);
        namespace.onConnect(remaining);
        Set<String> rooms = remaining.getAllRooms();
        leaving.joinRooms(new HashSet<>(Arrays.asList("lobby", "private")));
        remaining.joinRoom("lobby");
        assertTrue(rooms.contains("lobby"));
        assertThrows(UnsupportedOperationException.class, () -> rooms.add("extra"));

        namespace.onDisconnect(leaving);
        assertTrue(leaving.getAllRooms().isEmpty());
        assertFalse(namespace.getRooms().contains("private"));
        assertEquals(1, remaining.getCurrentRoomSize("lobby"));
        namespace.getRoomOperations("lobby").sendEvent("joined");
        assertNotNull(remaining.getBaseClient().getPacketsQueue(Transport.WEBSOCKET).poll());
        assertTrue(leaving.getBaseClient().getPacketsQueue(Transport.WEBSOCKET).isEmpty());

        remaining.leaveRoom("lobby");
        assertEquals(Collections.singleton(namespace.getName()), rooms);
        assertFalse(namespace.getRooms().contains("lobby"));
    }

    @Test
    public void joinSurvivesConcurrentLeaveByAnotherClient() throws Exception {
        NamespaceClient first = client(1);
        NamespaceClient second = client(2);
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> other = executor.submit(() -> {
                joinAndLeave(second, first, start);
                return null;
            });
            joinAndLeave(first, second, start);
            other.get(10, TimeUnit.SECONDS);
            assertTrue(namespace.getRooms().isEmpty());
        } finally {
            executor.shutdownNow();
        }
    }

    private void joinAndLeave(NamespaceClient client, NamespaceClient other, CyclicBarrier start) throws Exception {
        Queue<Packet> packets = client.getBaseClient().getPacketsQueue(Transport.WEBSOCKET);
        start.await(10, TimeUnit.SECONDS);
        for (int i = 0; i < 10000; i++) {
            client.joinRoom("lobby");
            assertTrue(client.getAllRooms().contains("lobby"));
            // Exclude the other client so only this join's broadcast can satisfy the assertion.
            namespace.getRoomOperations("lobby").sendEvent("joined", other);
            assertNotNull("Joined client missed its room broadcast", packets.poll());
            assertTrue("Joined client received a duplicate broadcast", packets.isEmpty());
            client.leaveRoom("lobby");
        }
        assertTrue(client.getAllRooms().isEmpty());
    }
}
