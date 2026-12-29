package com.anike.beam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anike.beam.signaling.ForwardedSignal;
import com.anike.beam.signaling.SignalMessage;
import com.anike.beam.transfer.TransferDto;
import com.anike.beam.transfer.TransferStatusEvent;
import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.Type;
import java.util.concurrent.CompletableFuture;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.simp.user.SimpUser;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

class BeamWebSocketIntegrationTest extends AbstractBeamIntegrationTest {

    @Autowired
    private SimpUserRegistry userRegistry;

    private final List<StompSession> openSessions = new ArrayList<>();
    private final List<WebSocketStompClient> openClients = new ArrayList<>();

    @AfterEach
    void closeSessions() {
        for (StompSession session : openSessions) {
            try {
                if (session.isConnected()) {
                    session.disconnect();
                }
            } catch (RuntimeException ignored) {
                // Best-effort cleanup between tests.
            }
        }
        for (WebSocketStompClient client : openClients) {
            try {
                client.stop();
            } catch (RuntimeException ignored) {
                // Best-effort cleanup between tests.
            }
        }
        openSessions.clear();
        openClients.clear();
    }

    @Test
    void devicesTopicAndPresenceUpdateOnConnectAndDisconnect() throws Exception {
        TestDevice observer = register(unique("Observer"));
        TestDevice newcomer = register(unique("Newcomer"));

        StompSession observerSession = connect(observer);
        CollectingHandler<Map> topic = subscribe(observerSession, observer, "/topic/devices", Map.class);
        await(() -> isOnline(observer, observer.id()), Duration.ofSeconds(5));

        StompSession newcomerSession = connect(newcomer);
        Map<?, ?> event = topic.poll(Duration.ofSeconds(5));
        assertThat(event).isNotNull();
        assertThat(event.get("type")).isEqualTo("DEVICES_CHANGED");
        assertThat(event.get("at")).isNotNull();

        await(() -> {
            JsonNode list = deviceList(observer);
            return findDevice(list, newcomer.id()).path("online").asBoolean()
                    && findDevice(list, observer.id()).path("online").asBoolean()
                    && findDevice(list, newcomer.id()).path("nearby").asBoolean();
        }, Duration.ofSeconds(5));

        newcomerSession.disconnect();
        await(() -> !findDevice(deviceList(observer), newcomer.id()).path("online").asBoolean(), Duration.ofSeconds(5));
    }

    @Test
    void incomingTransferAndStatusEventsReachTheRightDevices() throws Exception {
        TestDevice alice = register(unique("Alice"));
        TestDevice bob = register(unique("Bob"));
        StompSession aliceSession = connect(alice);
        StompSession bobSession = connect(bob);
        await(() -> isOnline(alice, bob.id()), Duration.ofSeconds(5));

        CollectingHandler<TransferDto> incoming =
                subscribe(bobSession, bob, "/user/queue/incoming", TransferDto.class);
        CollectingHandler<TransferStatusEvent> statuses =
                subscribe(aliceSession, alice, "/user/queue/status", TransferStatusEvent.class);

        var createdResult = postText(alice, "live text over stomp", bob.id());
        assertThat(createdResult.getResponse().getStatus()).isEqualTo(201);
        String transferId = json(createdResult).path("id").asText();

        TransferDto pushed = incoming.poll(Duration.ofSeconds(5));
        assertThat(pushed).isNotNull();
        assertThat(pushed.id()).isEqualTo(transferId);
        assertThat(pushed.textContent()).isEqualTo("live text over stomp");
        assertThat(pushed.senderDeviceId()).isEqualTo(alice.id());
        assertThat(pushed.senderName()).isEqualTo(alice.name());
        assertThat(pushed.recipients()).hasSize(1);
        assertThat(pushed.recipients().get(0).deviceId()).isEqualTo(bob.id());
        assertThat(pushed.recipients().get(0).status().name()).isEqualTo("NOTIFIED");
        assertThat(statuses.poll(Duration.ofMillis(250))).isNull();

        mockMvc.perform(post("/api/transfers/{id}/ack", transferId)
                        .header(HttpHeaders.AUTHORIZATION, bob.bearer()))
                .andExpect(status().isOk());

        TransferStatusEvent downloaded = statuses.poll(Duration.ofSeconds(5));
        assertThat(downloaded).isNotNull();
        assertThat(downloaded.transferId()).isEqualTo(transferId);
        assertThat(downloaded.senderDeviceId()).isEqualTo(alice.id());
        assertThat(downloaded.deviceId()).isEqualTo(bob.id());
        assertThat(downloaded.transport().name()).isEqualTo("RELAY");
        assertThat(downloaded.status().name()).isEqualTo("DOWNLOADED");
    }

    @Test
    void offlineRecipientIsNotifiedWhenInboxIsOpened() throws Exception {
        TestDevice alice = register(unique("Alice"));
        TestDevice bob = register(unique("Bob"));
        // Neither device has a WebSocket yet: Bob's row starts PENDING.
        var createdResult = postText(alice, "waiting for bob", bob.id());
        assertThat(createdResult.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(createdResult).path("recipients").get(0).path("status").asText()).isEqualTo("PENDING");

        StompSession aliceSession = connect(alice);
        StompSession bobSession = connect(bob);
        await(() -> isOnline(alice, bob.id()), Duration.ofSeconds(5));
        CollectingHandler<TransferStatusEvent> statuses =
                subscribe(aliceSession, alice, "/user/queue/status", TransferStatusEvent.class);

        // Bob's client fetches /api/inbox on connect; that flips PENDING -> NOTIFIED.
        mockMvc.perform(get("/api/inbox").header(HttpHeaders.AUTHORIZATION, bob.bearer()))
                .andExpect(status().isOk());
        TransferStatusEvent notified = statuses.poll(Duration.ofSeconds(5));
        assertThat(notified).isNotNull();
        assertThat(notified.deviceId()).isEqualTo(bob.id());
        assertThat(notified.status().name()).isEqualTo("NOTIFIED");
    }

    @Test
    void signalingRelaysOnlyBetweenNearbyOnlineDevices() throws Exception {
        // Alice reaches Bob via localhost; Bob is a separate device on the host's
        // private LAN subnet. They count as nearby for signaling.
        TestDevice alice = register(unique("Alice"), "127.0.0.1");
        TestDevice bob = register(unique("Bob"), "192.168.50.21");
        TestDevice remote = register(unique("Remote"), "203.0.113.55");
        TestDevice offline = register(unique("Offline"), "192.168.50.77");

        StompSession aliceSession = connect(alice);
        StompSession bobSession = connect(bob);
        StompSession remoteSession = connect(remote);
        await(() -> isOnline(alice, bob.id()) && isOnline(alice, remote.id()), Duration.ofSeconds(5));

        CollectingHandler<ForwardedSignal> aliceSignals =
                subscribe(aliceSession, alice, "/user/queue/signal", ForwardedSignal.class);
        CollectingHandler<ForwardedSignal> bobSignals =
                subscribe(bobSession, bob, "/user/queue/signal", ForwardedSignal.class);
        CollectingHandler<ForwardedSignal> remoteSignals =
                subscribe(remoteSession, remote, "/user/queue/signal", ForwardedSignal.class);

        JsonNode offerPayload = objectMapper.readTree("{\"type\":\"offer\",\"sdp\":\"fake-offer-sdp\"}");
        aliceSession.send("/app/signal/" + bob.id(), new SignalMessage("offer", "direct-1", offerPayload));

        ForwardedSignal offer = bobSignals.poll(Duration.ofSeconds(5));
        assertThat(offer).isNotNull();
        assertThat(offer.type()).isEqualTo("offer");
        assertThat(offer.transferId()).isEqualTo("direct-1");
        assertThat(offer.fromDeviceId()).isEqualTo(alice.id());
        assertThat(offer.fromName()).isEqualTo(alice.name());
        assertThat(offer.payload().path("sdp").asText()).isEqualTo("fake-offer-sdp");

        JsonNode answerPayload = objectMapper.readTree("{\"type\":\"answer\",\"sdp\":\"fake-answer-sdp\"}");
        bobSession.send("/app/signal/" + alice.id(), new SignalMessage("answer", "direct-1", answerPayload));
        ForwardedSignal answer = aliceSignals.poll(Duration.ofSeconds(5));
        assertThat(answer).isNotNull();
        assertThat(answer.type()).isEqualTo("answer");
        assertThat(answer.fromDeviceId()).isEqualTo(bob.id());
        assertThat(answer.payload().path("sdp").asText()).isEqualTo("fake-answer-sdp");

        JsonNode icePayload = objectMapper.readTree(
                "{\"candidate\":\"candidate:1 1 udp 2122260223 192.168.1.5 55000 typ host\",\"sdpMid\":\"0\"}");
        bobSession.send("/app/signal/" + alice.id(), new SignalMessage("ice", "direct-1", icePayload));
        ForwardedSignal ice = aliceSignals.poll(Duration.ofSeconds(5));
        assertThat(ice).isNotNull();
        assertThat(ice.type()).isEqualTo("ice");
        assertThat(ice.payload().path("candidate").asText()).contains("typ host");

        // Across network groups the server refuses to relay signaling.
        aliceSession.send("/app/signal/" + remote.id(), new SignalMessage("offer", "direct-remote", offerPayload));
        ForwardedSignal notNearby = aliceSignals.poll(Duration.ofSeconds(5));
        assertThat(notNearby).isNotNull();
        assertThat(notNearby.type()).isEqualTo("error");
        assertThat(notNearby.transferId()).isEqualTo("direct-remote");
        assertThat(notNearby.payload().path("code").asText()).isEqualTo("NOT_NEARBY");
        assertThat(remoteSignals.poll(Duration.ofMillis(300))).isNull();

        // Offline nearby devices cannot be signaled either.
        aliceSession.send("/app/signal/" + offline.id(), new SignalMessage("offer", "direct-offline", offerPayload));
        ForwardedSignal peerOffline = aliceSignals.poll(Duration.ofSeconds(5));
        assertThat(peerOffline).isNotNull();
        assertThat(peerOffline.payload().path("code").asText()).isEqualTo("PEER_OFFLINE");

        // Unknown message types are rejected and never forwarded.
        aliceSession.send("/app/signal/" + bob.id(), new SignalMessage("execute", "direct-2", offerPayload));
        ForwardedSignal badSignal = aliceSignals.poll(Duration.ofSeconds(5));
        assertThat(badSignal).isNotNull();
        assertThat(badSignal.payload().path("code").asText()).isEqualTo("BAD_SIGNAL");
        assertThat(bobSignals.poll(Duration.ofMillis(300))).isNull();
    }

    @Test
    void connectingWithoutAValidDeviceTokenIsRejected() throws Exception {
        assertThat(connectFails("not-a-valid-token")).isTrue();

        TestDevice device = register(unique("Valid"));
        StompSession session = connect(device);
        assertThat(session.isConnected()).isTrue();
    }

    // -------------------------------------------------------------------- helpers

    private StompSession connect(TestDevice device) throws Exception {
        return connect(device.bearer());
    }

    private StompSession connect(String bearerToken) throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());
        client.setTaskScheduler(receiptScheduler());
        openClients.add(client);
        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", bearerToken);
        CompletableFuture<StompSession> future = client.connectAsync(
                "ws://localhost:" + port + "/ws",
                new WebSocketHttpHeaders(),
                connectHeaders,
                new StompSessionHandlerAdapter() {
                });
        StompSession session = future.get(5, TimeUnit.SECONDS);
        openSessions.add(session);
        return session;
    }

    private boolean connectFails(String bearerToken) throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new MappingJackson2MessageConverter());
        client.setTaskScheduler(receiptScheduler());
        openClients.add(client);
        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", bearerToken);
        CompletableFuture<StompSession> future = client.connectAsync(
                "ws://localhost:" + port + "/ws",
                new WebSocketHttpHeaders(),
                connectHeaders,
                new StompSessionHandlerAdapter() {
                });
        try {
            StompSession session = future.get(4, TimeUnit.SECONDS);
            openSessions.add(session);
            return false;
        } catch (ExecutionException e) {
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    private static ThreadPoolTaskScheduler receiptScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("beam-test-receipts-");
        scheduler.setDaemon(true);
        scheduler.initialize();
        return scheduler;
    }

    private <T> CollectingHandler<T> subscribe(
            StompSession session, TestDevice owner, String destination, Class<T> payloadType) throws Exception {
        CollectingHandler<T> handler = new CollectingHandler<>(payloadType, bytes -> {
            try {
                return objectMapper.readValue(bytes, payloadType);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        session.subscribe(destination, handler);
        // SUBSCRIBE is asynchronous on the wire; wait until the broker has
        // registered it for this device so immediately-following pushes cannot race it.
        await(() -> {
            SimpUser user = userRegistry.getUser(owner.id());
            if (user == null) {
                return false;
            }
            return user.getSessions().stream()
                    .flatMap(s -> s.getSubscriptions().stream())
                    .anyMatch(subscription -> destination.equals(subscription.getDestination()));
        }, Duration.ofSeconds(5));
        return handler;
    }

    private JsonNode deviceList(TestDevice viewer) {
        try {
            return json(mockMvc.perform(get("/api/devices").header(HttpHeaders.AUTHORIZATION, viewer.bearer()))
                    .andExpect(status().isOk()).andReturn());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private boolean isOnline(TestDevice viewer, String deviceId) {
        return findDevice(deviceList(viewer), deviceId).path("online").asBoolean();
    }

    private static JsonNode findDevice(JsonNode list, String id) {
        for (JsonNode device : list) {
            if (id.equals(device.path("id").asText())) {
                return device;
            }
        }
        throw new AssertionError("Device " + id + " not present in list");
    }

    /**
     * Receives the raw JSON bytes the broker sends (like the browser client,
     * which parses JSON itself) and decodes them into the expected type.
     */
    private static final class CollectingHandler<T> implements StompFrameHandler {
        private final Function<byte[], T> decoder;
        private final BlockingQueue<T> messages = new LinkedBlockingQueue<>();

        private CollectingHandler(Class<T> payloadType, Function<byte[], T> decoder) {
            this.decoder = decoder;
        }

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            if (payload instanceof byte[] bytes) {
                messages.add(decoder.apply(bytes));
            }
        }

        T poll(Duration timeout) throws InterruptedException {
            return messages.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
    }
}
