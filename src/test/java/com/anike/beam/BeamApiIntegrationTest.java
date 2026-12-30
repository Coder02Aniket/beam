package com.anike.beam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anike.beam.transfer.RecipientStatus;
import com.anike.beam.transfer.Transfer;
import com.anike.beam.transfer.TransferFile;
import com.anike.beam.transfer.TransferRecipient;
import com.anike.beam.transfer.TransferRecipientRepository;
import com.anike.beam.transfer.TransferService;
import com.anike.beam.transfer.TransferType;
import com.anike.beam.transfer.Transport;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

class BeamApiIntegrationTest extends AbstractBeamIntegrationTest {

    @Autowired
    private TransferService transferService;

    @Autowired
    private TransferRecipientRepository recipientRepository;

    // ------------------------------------------------------------------ devices

    @Test
    void registrationComputesNearbyAndProtectsTheApi() throws Exception {
        String ipA = "198.51.100.10";
        String phoneIp = "198.51.100.25";
        String tabletIp = "198.51.100.199";
        String ipB = "203.0.113.55";
        String deskName = unique("Desk");

        MvcResult registered = mockMvc.perform(post("/api/devices/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", deskName)))
                        .with(request -> {
                            request.setRemoteAddr(ipA);
                            return request;
                        }))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.device.name").value(deskName))
                .andExpect(jsonPath("$.device.self").value(true))
                .andExpect(jsonPath("$.device.nearby").value(false))
                .andExpect(jsonPath("$.device.online").value(false))
                .andExpect(jsonPath("$.device.networkGroupId").doesNotExist())
                .andReturn();
        String body = registered.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(ipA).doesNotContain("networkGroupId");
        JsonNode root = objectMapper.readTree(body);
        TestDevice desk = new TestDevice(root.path("device").path("id").asText(), root.path("token").asText(), deskName);
        assertThat(desk.id()).isNotBlank();
        assertThat(desk.token()).isNotBlank();
        assertThat(root.path("expiresAt").asText()).isNotBlank();
        assertThat(registered.getResponse().getHeader("Cache-Control")).contains("no-store");

        mockMvc.perform(get("/api/devices"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mockMvc.perform(get("/api/devices").header(HttpHeaders.AUTHORIZATION, "Bearer not-a-real-token"))
                .andExpect(status().isUnauthorized());

        // Same /24 with different host addresses counts as the same network.
        TestDevice phone = register(unique("Phone"), phoneIp);
        TestDevice tablet = register(unique("Tablet"), tabletIp);
        TestDevice remote = register(unique("Remote"), ipB);

        JsonNode list = json(mockMvc.perform(get("/api/devices").header(HttpHeaders.AUTHORIZATION, desk.bearer()))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(findDevice(list, desk.id()).path("self").asBoolean()).isTrue();
        assertThat(findDevice(list, desk.id()).path("nearby").asBoolean()).isFalse();
        assertThat(findDevice(list, phone.id()).path("nearby").asBoolean()).isTrue();
        assertThat(findDevice(list, phone.id()).path("self").asBoolean()).isFalse();
        assertThat(findDevice(list, tablet.id()).path("nearby").asBoolean()).isTrue();
        assertThat(findDevice(list, remote.id()).path("nearby").asBoolean()).isFalse();
        assertThat(findDevice(list, remote.id()).path("online").asBoolean()).isFalse();

        // Public representation never carries raw IPs or internal group hashes.
        String listBody = mockMvc.perform(get("/api/devices").header(HttpHeaders.AUTHORIZATION, desk.bearer()))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(listBody).doesNotContain(ipA, phoneIp, tabletIp, ipB).doesNotContain("networkGroupId");
    }

    @Test
    void nearbyUsesSubnetPrefixesAndTreatsLocalhostAsOnThePrivateLan() throws Exception {
        TestDevice laptop = register(unique("Laptop"), "127.0.0.1");
        TestDevice phone = register(unique("Phone"), "192.168.50.21");
        TestDevice tablet = register(unique("Tablet"), "192.168.50.99");
        TestDevice neighbourSubnet = register(unique("Neighbour"), "192.168.51.21");
        TestDevice publicPeer = register(unique("Public"), "203.0.113.9");

        // A browser on the server host (localhost) is physically on this LAN and
        // counts as nearby to private-network clients; public addresses stay remote.
        JsonNode fromLaptop = devices(laptop);
        assertThat(findDevice(fromLaptop, phone.id()).path("nearby").asBoolean()).isTrue();
        assertThat(findDevice(fromLaptop, tablet.id()).path("nearby").asBoolean()).isTrue();
        assertThat(findDevice(fromLaptop, publicPeer.id()).path("nearby").asBoolean()).isFalse();

        // Two different addresses in the same /24 are nearby in both directions.
        JsonNode fromPhone = devices(phone);
        assertThat(findDevice(fromPhone, laptop.id()).path("nearby").asBoolean()).isTrue();
        assertThat(findDevice(fromPhone, tablet.id()).path("nearby").asBoolean()).isTrue();
        assertThat(findDevice(fromPhone, neighbourSubnet.id()).path("nearby").asBoolean()).isFalse();
        assertThat(findDevice(fromPhone, publicPeer.id()).path("nearby").asBoolean()).isFalse();

        // A neighbouring subnet is a different network for non-loopback clients.
        JsonNode fromNeighbour = devices(neighbourSubnet);
        assertThat(findDevice(fromNeighbour, phone.id()).path("nearby").asBoolean()).isFalse();
        assertThat(findDevice(fromNeighbour, tablet.id()).path("nearby").asBoolean()).isFalse();
        assertThat(findDevice(fromNeighbour, publicPeer.id()).path("nearby").asBoolean()).isFalse();
    }

    @Test
    void namesAreValidatedUniqueAndOnlySelfCanRename() throws Exception {
        String original = unique("Laptop");
        TestDevice laptop = register(original);
        TestDevice phone = register(unique("Phone"));

        // Duplicate display names are rejected.
        mockMvc.perform(post("/api/devices/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", original))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));

        // Missing name gets a friendly generated name.
        MvcResult generated = mockMvc.perform(post("/api/devices/register")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated())
                .andReturn();
        assertThat(json(generated).path("device").path("name").asText()).isNotBlank();

        // Too-long names are rejected by bean validation.
        mockMvc.perform(post("/api/devices/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "x".repeat(33)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors.name").exists());

        String renamed = unique("Studio Laptop");
        mockMvc.perform(patch("/api/devices/{id}", laptop.id())
                        .header(HttpHeaders.AUTHORIZATION, laptop.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "  " + renamed + "  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(renamed))
                .andExpect(jsonPath("$.self").value(true));

        JsonNode listForPhone = json(mockMvc.perform(get("/api/devices").header(HttpHeaders.AUTHORIZATION, phone.bearer()))
                .andExpect(status().isOk()).andReturn());
        assertThat(findDevice(listForPhone, laptop.id()).path("name").asText()).isEqualTo(renamed);

        // Another device cannot rename this one.
        mockMvc.perform(patch("/api/devices/{id}", laptop.id())
                        .header(HttpHeaders.AUTHORIZATION, phone.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Hijacked"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // Blank and duplicate names are rejected on rename too.
        mockMvc.perform(patch("/api/devices/{id}", laptop.id())
                        .header(HttpHeaders.AUTHORIZATION, laptop.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.name").exists());

        mockMvc.perform(patch("/api/devices/{id}", laptop.id())
                        .header(HttpHeaders.AUTHORIZATION, laptop.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", phone.name()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NAME_TAKEN"));
    }

    // --------------------------------------------------------------------- text

    @Test
    void textTransferTracksEachRecipientAndEnforcesAccess() throws Exception {
        TestDevice alice = register(unique("Alice"));
        TestDevice bob = register(unique("Bob"));
        TestDevice carol = register(unique("Carol"));
        TestDevice dave = register(unique("Dave"));

        MvcResult createdResult = postText(alice, "Hello from the switchboard", bob.id(), carol.id());
        assertThat(createdResult.getResponse().getStatus()).isEqualTo(201);
        JsonNode created = json(createdResult);
        String transferId = created.path("id").asText();
        assertThat(transferId).isNotBlank();
        assertThat(created.path("type").asText()).isEqualTo("TEXT");
        assertThat(created.path("textContent").asText()).isEqualTo("Hello from the switchboard");
        assertThat(created.path("senderDeviceId").asText()).isEqualTo(alice.id());
        assertThat(created.path("senderName").asText()).isEqualTo(alice.name());
        assertThat(created.path("recipients")).hasSize(2);
        for (JsonNode recipient : created.path("recipients")) {
            assertThat(recipient.path("transport").asText()).isEqualTo("RELAY");
            assertThat(recipient.path("status").asText()).isEqualTo("PENDING");
            assertThat(recipient.path("deviceName").asText()).isNotBlank();
        }
        assertThat(created.path("createdAt").asText()).isNotBlank();
        assertThat(created.path("expiresAt").asText()).isNotBlank();

        // Bob's inbox contains only his own item and flips PENDING -> NOTIFIED.
        JsonNode bobInbox = inbox(bob);
        assertThat(bobInbox).hasSize(1);
        JsonNode item = bobInbox.get(0);
        assertThat(item.path("transferId").asText()).isEqualTo(transferId);
        assertThat(item.path("senderName").asText()).isEqualTo(alice.name());
        assertThat(item.path("textContent").asText()).isEqualTo("Hello from the switchboard");
        assertThat(item.path("transport").asText()).isEqualTo("RELAY");
        assertThat(item.path("status").asText()).isEqualTo("NOTIFIED");

        JsonNode senderView = getTransfer(alice, transferId);
        assertThat(statusFor(senderView, bob.id())).isEqualTo("NOTIFIED");
        assertThat(statusFor(senderView, carol.id())).isEqualTo("PENDING");

        // An unrelated device can neither see nor acknowledge the transfer.
        mockMvc.perform(get("/api/transfers/{id}", transferId).header(HttpHeaders.AUTHORIZATION, dave.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/transfers/{id}/download", transferId)
                        .header(HttpHeaders.AUTHORIZATION, dave.bearer()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/transfers/{id}/ack", transferId).header(HttpHeaders.AUTHORIZATION, dave.bearer()))
                .andExpect(status().isForbidden());
        assertThat(inbox(dave)).isEmpty();

        // A recipient only sees their own delivery row.
        JsonNode bobView = json(mockMvc.perform(get("/api/transfers/{id}", transferId)
                        .header(HttpHeaders.AUTHORIZATION, bob.bearer()))
                .andExpect(status().isOk()).andReturn());
        assertThat(bobView.path("recipients")).hasSize(1);
        assertThat(bobView.path("recipients").get(0).path("deviceId").asText()).isEqualTo(bob.id());
        assertThat(bobView.toString()).doesNotContain(carol.id());

        // Bob acknowledges; only Bob's row changes.
        JsonNode acked = json(mockMvc.perform(post("/api/transfers/{id}/ack", transferId)
                        .header(HttpHeaders.AUTHORIZATION, bob.bearer()))
                .andExpect(status().isOk()).andReturn());
        assertThat(acked.path("recipients")).hasSize(1);
        assertThat(acked.path("recipients").get(0).path("status").asText()).isEqualTo("DOWNLOADED");
        // A second acknowledgement is idempotent.
        mockMvc.perform(post("/api/transfers/{id}/ack", transferId).header(HttpHeaders.AUTHORIZATION, bob.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recipients[0].status").value("DOWNLOADED"));

        JsonNode afterAck = getTransfer(alice, transferId);
        assertThat(statusFor(afterAck, bob.id())).isEqualTo("DOWNLOADED");
        assertThat(statusFor(afterAck, carol.id())).isEqualTo("PENDING");

        // Carol sees her own pending inbox item and can collect it later.
        JsonNode carolInbox = inbox(carol);
        assertThat(carolInbox).hasSize(1);
        assertThat(carolInbox.get(0).path("status").asText()).isEqualTo("NOTIFIED");
    }

    @Test
    void textTransferValidatesInputAndTargets() throws Exception {
        TestDevice alice = register(unique("Alice"));
        TestDevice bob = register(unique("Bob"));

        assertThat(postText(alice, "   ", bob.id()).getResponse().getStatus()).isEqualTo(400);
        assertThat(json(postText(alice, "   ", bob.id())).path("code").asText()).isEqualTo("EMPTY_TEXT");

        MvcResult noRecipients = postText(alice, "Hi");
        assertThat(noRecipients.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(noRecipients).path("code").asText()).isEqualTo("NO_RECIPIENTS");

        MvcResult self = postText(alice, "Hi", alice.id());
        assertThat(self.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(self).path("code").asText()).isEqualTo("SELF_TARGET");

        MvcResult unknown = postText(alice, "Hi", UUID.randomUUID().toString());
        assertThat(unknown.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(unknown).path("code").asText()).isEqualTo("UNKNOWN_RECIPIENT");

        MvcResult tooLong = postText(alice, "a".repeat(200_001), bob.id());
        assertThat(tooLong.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(tooLong).path("code").asText()).isEqualTo("TEXT_TOO_LONG");

        MockMultipartHttpServletRequestBuilder badType = multipart("/api/transfers");
        badType.param("type", "VIDEO").param("text", "nope").param("recipientIds", bob.id());
        mockMvc.perform(badType.header(HttpHeaders.AUTHORIZATION, alice.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TYPE"));

        assertThat(inbox(bob)).isEmpty();
    }

    // --------------------------------------------------------------------- file

    @Test
    void fileTransferStreamsUpstreamAndDownstreamWithSafeHeaders() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));
        TestDevice outsider = register(unique("Outsider"));

        byte[] content = "Beam streams this file instead of buffering it.\n".repeat(2500)
                .getBytes(StandardCharsets.UTF_8);
        String fileName = "résumé notes.txt";
        MvcResult createdResult = postFile(sender, fileName, "text/plain", content, recipient.id());
        assertThat(createdResult.getResponse().getStatus()).isEqualTo(201);
        JsonNode created = json(createdResult);
        String transferId = created.path("id").asText();
        assertThat(created.path("type").asText()).isEqualTo("FILE");
        assertThat(created.path("fileName").asText()).isEqualTo(fileName);
        assertThat(created.path("sizeBytes").asLong()).isEqualTo(content.length);
        assertThat(created.path("contentType").asText()).startsWith("text/plain");
        assertThat(created.path("textContent").isNull() || created.path("textContent").isMissingNode()).isTrue();
        assertThat(created.path("recipients").get(0).path("status").asText()).isEqualTo("PENDING");
        // The legacy single-file fields stay populated alongside the files list.
        assertThat(created.path("files")).hasSize(1);
        assertThat(created.path("files").get(0).path("fileName").asText()).isEqualTo(fileName);
        assertThat(created.path("files").get(0).path("sizeBytes").asLong()).isEqualTo(content.length);
        assertThat(created.path("files").get(0).path("id").asText()).isNotBlank();

        String storageKey = transferRepository.findById(transferId).orElseThrow().getStorageKey();
        assertThat(storageKey).isNotBlank();
        assertThat(fileStorage.exists(storageKey)).isTrue();
        assertThat(transferFileRepository.findByTransferIdOrderByPositionAsc(transferId))
                .singleElement()
                .extracting(TransferFile::getStorageKey)
                .isEqualTo(storageKey);

        // Outsiders are refused before any file metadata or bytes are revealed.
        mockMvc.perform(get("/api/transfers/{id}/download", transferId)
                        .header(HttpHeaders.AUTHORIZATION, outsider.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/transfers/{id}", transferId).header(HttpHeaders.AUTHORIZATION, outsider.bearer()))
                .andExpect(status().isForbidden());

        MvcResult downloaded = download(recipient, transferId);
        assertThat(downloaded.getResponse().getContentAsByteArray()).isEqualTo(content);
        assertThat(downloaded.getResponse().getContentType()).startsWith("text/plain");
        assertThat(downloaded.getResponse().getContentLength()).isEqualTo(content.length);
        String disposition = downloaded.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION);
        assertThat(disposition).startsWith("attachment");
        assertThat(disposition).containsIgnoringCase("filename*=UTF-8''r%C3%A9sum%C3%A9%20notes.txt");
        assertThat(disposition).doesNotContain("\r").doesNotContain("\n");

        JsonNode senderView = getTransfer(sender, transferId);
        assertThat(statusFor(senderView, recipient.id())).isEqualTo("DOWNLOADED");

        // The sender may also fetch the stored copy; doing so changes no recipient state.
        MvcResult senderDownload = download(sender, transferId);
        assertThat(senderDownload.getResponse().getContentAsByteArray()).isEqualTo(content);
        assertThat(statusFor(getTransfer(sender, transferId), recipient.id())).isEqualTo("DOWNLOADED");

        // The per-file endpoint returns the same bytes and reports delivery.
        String fileId = created.path("files").get(0).path("id").asText();
        MvcResult perFileDownload = downloadFile(sender, transferId, fileId);
        assertThat(perFileDownload.getResponse().getContentAsByteArray()).isEqualTo(content);
        assertThat(perFileDownload.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("false");
        MvcResult recipientPerFile = downloadFile(recipient, transferId, fileId);
        assertThat(recipientPerFile.getResponse().getContentAsByteArray()).isEqualTo(content);
        assertThat(recipientPerFile.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("true");
    }

    @Test
    void multiFileTransferStreamsEachFileAndMarksReceivedAfterTheLastOne() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));
        TestDevice fallback = register(unique("Fallback"));
        TestDevice outsider = register(unique("Outsider"));

        byte[] first = "first file body\n".repeat(200).getBytes(StandardCharsets.UTF_8);
        byte[] second = "second file body with unicode ✓\n".repeat(120).getBytes(StandardCharsets.UTF_8);
        MvcResult createdResult = postFiles(sender, List.of(
                upload("notes.txt", "text/plain", first),
                upload("..\\..\\photo data.bin", "application/octet-stream", second)), recipient.id());
        assertThat(createdResult.getResponse().getStatus()).isEqualTo(201);
        JsonNode created = json(createdResult);
        String transferId = created.path("id").asText();
        assertThat(created.path("type").asText()).isEqualTo("FILE");
        assertThat(created.path("files")).hasSize(2);
        JsonNode file0 = created.path("files").get(0);
        JsonNode file1 = created.path("files").get(1);
        assertThat(file0.path("fileName").asText()).isEqualTo("notes.txt");
        assertThat(file0.path("sizeBytes").asLong()).isEqualTo(first.length);
        assertThat(file0.path("contentType").asText()).startsWith("text/plain");
        assertThat(file1.path("fileName").asText()).isEqualTo("photo data.bin");
        assertThat(file1.path("sizeBytes").asLong()).isEqualTo(second.length);
        assertThat(file1.path("contentType").asText()).startsWith("application/octet-stream");
        assertThat(file0.path("id").asText()).isNotBlank().isNotEqualTo(file1.path("id").asText());
        // Legacy single-file fields mirror the first file.
        assertThat(created.path("fileName").asText()).isEqualTo("notes.txt");
        assertThat(created.path("sizeBytes").asLong()).isEqualTo(first.length);

        List<TransferFile> stored = transferFileRepository.findByTransferIdOrderByPositionAsc(transferId);
        assertThat(stored).hasSize(2);
        assertThat(stored.get(0).getStorageKey()).isNotEqualTo(stored.get(1).getStorageKey());
        assertThat(fileStorage.exists(stored.get(0).getStorageKey())).isTrue();
        assertThat(fileStorage.exists(stored.get(1).getStorageKey())).isTrue();

        String file0Id = file0.path("id").asText();
        String file1Id = file1.path("id").asText();

        JsonNode recipientInbox = inbox(recipient);
        assertThat(recipientInbox).hasSize(1);
        assertThat(recipientInbox.get(0).path("files")).hasSize(2);
        assertThat(recipientInbox.get(0).path("files").get(1).path("fileName").asText()).isEqualTo("photo data.bin");
        assertThat(recipientInbox.get(0).path("status").asText()).isEqualTo("NOTIFIED");

        // Adding a fallback recipient keeps every file with the transfer.
        JsonNode added = json(mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, sender.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of(fallback.id())))))
                .andExpect(status().isOk()).andReturn());
        assertThat(added.path("files")).hasSize(2);
        assertThat(inbox(fallback).get(0).path("files")).hasSize(2);

        // Outsiders are refused, and unknown file ids inside a transfer are 404.
        mockMvc.perform(get("/api/transfers/{id}/files/{fileId}/download", transferId, file0Id)
                        .header(HttpHeaders.AUTHORIZATION, outsider.bearer()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/transfers/{id}/files/{fileId}/download", transferId, "not-a-file")
                        .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("FILE_NOT_FOUND"));

        // The first file alone does not mark the recipient as delivered.
        MvcResult firstDownload = downloadFile(recipient, transferId, file0Id);
        assertThat(firstDownload.getResponse().getContentAsByteArray()).isEqualTo(first);
        assertThat(firstDownload.getResponse().getContentType()).startsWith("text/plain");
        assertThat(firstDownload.getResponse().getContentLength()).isEqualTo(first.length);
        assertThat(firstDownload.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("attachment").containsIgnoringCase("notes.txt");
        assertThat(firstDownload.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("false");
        assertThat(statusFor(getTransfer(sender, transferId), recipient.id())).isEqualTo("NOTIFIED");

        MvcResult firstAgain = downloadFile(recipient, transferId, file0Id);
        assertThat(firstAgain.getResponse().getContentAsByteArray()).isEqualTo(first);
        assertThat(firstAgain.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("false");
        assertThat(statusFor(getTransfer(sender, transferId), recipient.id())).isEqualTo("NOTIFIED");

        // The sender can fetch any individual file without changing recipient state.
        MvcResult senderDownload = downloadFile(sender, transferId, file1Id);
        assertThat(senderDownload.getResponse().getContentAsByteArray()).isEqualTo(second);
        assertThat(senderDownload.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("false");
        assertThat(statusFor(getTransfer(sender, transferId), recipient.id())).isEqualTo("NOTIFIED");

        // The final missing file completes the set.
        MvcResult secondDownload = downloadFile(recipient, transferId, file1Id);
        assertThat(secondDownload.getResponse().getContentAsByteArray()).isEqualTo(second);
        assertThat(secondDownload.getResponse().getContentLength()).isEqualTo(second.length);
        assertThat(secondDownload.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("attachment").containsIgnoringCase("photo%20data.bin").doesNotContain("..");
        assertThat(secondDownload.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("true");
        assertThat(statusFor(getTransfer(sender, transferId), recipient.id())).isEqualTo("DOWNLOADED");

        // Subsequent downloads from the same recipient also report delivered.
        MvcResult completedAgain = downloadFile(recipient, transferId, file0Id);
        assertThat(completedAgain.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("true");
    }

    @Test
    void multiFileTransfersEnforceFileCountAndCombinedSize() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));
        long transfersBefore = transferRepository.count();
        long filesBefore = transferFileRepository.count();

        List<MockMultipartFile> eleven = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            eleven.add(upload("file-" + i + ".txt", "text/plain", ("body-" + i).getBytes(StandardCharsets.UTF_8)));
        }
        MvcResult tooMany = postFiles(sender, eleven, recipient.id());
        assertThat(tooMany.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(tooMany).path("code").asText()).isEqualTo("TOO_MANY_FILES");

        // The test profile caps the combined size at 10 MB; two 6 MB files exceed it.
        byte[] sixMb = new byte[6 * 1024 * 1024];
        MvcResult tooLarge = postFiles(sender, List.of(
                upload("big-one.bin", "application/octet-stream", sixMb),
                upload("big-two.bin", "application/octet-stream", sixMb)), recipient.id());
        assertThat(tooLarge.getResponse().getStatus()).isEqualTo(413);
        assertThat(json(tooLarge).path("code").asText()).isEqualTo("TRANSFER_TOO_LARGE");

        // Rejected requests leave no transfer rows, file rows or inbox items behind.
        assertThat(transferRepository.count()).isEqualTo(transfersBefore);
        assertThat(transferFileRepository.count()).isEqualTo(filesBefore);
        assertThat(inbox(recipient)).isEmpty();
    }

    @Test
    void fileNamesAreSanitizedAndEmptyFilesAreAllowed() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));

        MvcResult traversal = postFile(sender, "..\\..\\evil.txt", "text/plain", "x".getBytes(StandardCharsets.UTF_8),
                recipient.id());
        assertThat(traversal.getResponse().getStatus()).isEqualTo(201);
        JsonNode traversalJson = json(traversal);
        assertThat(traversalJson.path("fileName").asText()).isEqualTo("evil.txt");
        String traversalId = traversalJson.path("id").asText();
        MvcResult downloaded = download(recipient, traversalId);
        assertThat(downloaded.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .startsWith("attachment").doesNotContain("..").doesNotContain("\\");

        // Empty files still produce a valid, downloadable transfer.
        MvcResult empty = postFile(sender, "empty.bin", "application/octet-stream", new byte[0], recipient.id());
        assertThat(empty.getResponse().getStatus()).isEqualTo(201);
        JsonNode emptyJson = json(empty);
        assertThat(emptyJson.path("sizeBytes").asLong()).isZero();
        MvcResult emptyDownload = download(recipient, emptyJson.path("id").asText());
        assertThat(emptyDownload.getResponse().getContentAsByteArray()).isEmpty();

        // Very long names are shortened but keep their extension.
        String longName = "a".repeat(300) + ".pdf";
        MvcResult longNameResult = postFile(sender, longName, "application/pdf",
                "%PDF-1.4".getBytes(StandardCharsets.UTF_8), recipient.id());
        assertThat(longNameResult.getResponse().getStatus()).isEqualTo(201);
        JsonNode longJson = json(longNameResult);
        assertThat(longJson.path("fileName").asText()).hasSizeLessThanOrEqualTo(180).endsWith(".pdf");
    }

    @Test
    void fileUploadsValidateTypePresenceAndTargets() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));

        MockMultipartHttpServletRequestBuilder missingFile = multipart("/api/transfers");
        missingFile.param("type", "FILE").param("recipientIds", recipient.id());
        mockMvc.perform(missingFile.header(HttpHeaders.AUTHORIZATION, sender.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("FILE_REQUIRED"));

        MockMultipartFile file = new MockMultipartFile("file", "a.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8));
        MockMultipartHttpServletRequestBuilder selfTarget = multipart("/api/transfers");
        selfTarget.file(file);
        selfTarget.param("type", "FILE");
        selfTarget.param("recipientIds", sender.id());
        mockMvc.perform(selfTarget.header(HttpHeaders.AUTHORIZATION, sender.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SELF_TARGET"));

        MockMultipartHttpServletRequestBuilder noTargets = multipart("/api/transfers");
        noTargets.file(file);
        noTargets.param("type", "FILE");
        mockMvc.perform(noTargets.header(HttpHeaders.AUTHORIZATION, sender.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NO_RECIPIENTS"));

        // No orphan objects should be left behind by rejected requests.
        assertThat(inbox(recipient)).isEmpty();
    }

    // ----------------------------------------------------------- relay fallback

    @Test
    void relayRecipientsCanBeAddedIdempotentlyForDirectFallback() throws Exception {
        TestDevice alice = register(unique("Alice"));
        TestDevice bob = register(unique("Bob"));
        TestDevice carol = register(unique("Carol"));
        TestDevice dave = register(unique("Dave"));

        JsonNode created = json(postText(alice, "First relay leg", bob.id()));
        String transferId = created.path("id").asText();

        JsonNode added = json(mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of(bob.id(), carol.id())))))
                .andExpect(status().isOk()).andReturn());
        assertThat(added.path("recipients")).hasSize(2);
        assertThat(findRecipient(added, carol.id()).path("transport").asText()).isEqualTo("RELAY");
        assertThat(findRecipient(added, carol.id()).path("status").asText()).isEqualTo("PENDING");
        assertThat(findRecipient(added, bob.id()).path("status").asText()).isEqualTo("PENDING");

        JsonNode carolInbox = inbox(carol);
        assertThat(carolInbox).hasSize(1);
        assertThat(carolInbox.get(0).path("transferId").asText()).isEqualTo(transferId);
        assertThat(carolInbox.get(0).path("textContent").asText()).isEqualTo("First relay leg");

        // Only the sender may add recipients.
        mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, dave.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of(dave.id())))))
                .andExpect(status().isForbidden());

        // Self, unknown devices and empty lists are rejected.
        mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of(alice.id())))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SELF_TARGET"));
        mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of(UUID.randomUUID().toString())))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNKNOWN_RECIPIENT"));
        mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors").exists());

        // Adding everyone again is a no-op rather than an error or duplicate.
        JsonNode again = json(mockMvc.perform(post("/api/transfers/{id}/recipients", transferId)
                        .header(HttpHeaders.AUTHORIZATION, alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("deviceIds", List.of(bob.id(), carol.id())))))
                .andExpect(status().isOk()).andReturn());
        assertThat(again.path("recipients")).hasSize(2);
    }

    // ------------------------------------------------------------------- expiry

    @Test
    void expiredTransfersReturnGoneAndCleanupRemovesRowsAndFiles() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));
        byte[] content = "this will expire".getBytes(StandardCharsets.UTF_8);
        JsonNode created = json(postFile(sender, "ephemeral.txt", "text/plain", content, recipient.id()));
        String transferId = created.path("id").asText();
        String storageKey = transferRepository.findById(transferId).orElseThrow().getStorageKey();
        assertThat(fileStorage.exists(storageKey)).isTrue();

        transferRepository.updateExpiry(transferId, Instant.now().minusSeconds(30));

        mockMvc.perform(get("/api/transfers/{id}", transferId).header(HttpHeaders.AUTHORIZATION, sender.bearer()))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("TRANSFER_EXPIRED"));
        mockMvc.perform(get("/api/transfers/{id}/download", transferId)
                        .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
                .andExpect(status().isGone());
        mockMvc.perform(post("/api/transfers/{id}/ack", transferId).header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
                .andExpect(status().isGone());
        assertThat(inbox(recipient)).isEmpty();
        assertThat(fileStorage.exists(storageKey)).isTrue();

        int removed = transferService.cleanupExpired();
        assertThat(removed).isGreaterThanOrEqualTo(1);
        assertThat(transferRepository.findById(transferId)).isEmpty();
        assertThat(fileStorage.exists(storageKey)).isFalse();

        mockMvc.perform(get("/api/transfers/{id}", transferId).header(HttpHeaders.AUTHORIZATION, sender.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSFER_NOT_FOUND"));
        mockMvc.perform(get("/api/transfers/{id}/download", transferId)
                        .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
                .andExpect(status().isNotFound());
        assertThat(inbox(recipient)).isEmpty();

        // Running cleanup again is harmless.
        assertThat(transferService.cleanupExpired()).isZero();
    }

    @Test
    void multiFileCleanupRemovesEveryStoredFileAndDownloadReceipt() throws Exception {
        TestDevice sender = register(unique("Sender"));
        TestDevice recipient = register(unique("Recipient"));
        JsonNode created = json(postFiles(sender, List.of(
                upload("one.txt", "text/plain", "one".getBytes(StandardCharsets.UTF_8)),
                upload("two.txt", "text/plain", "two".getBytes(StandardCharsets.UTF_8))), recipient.id()));
        String transferId = created.path("id").asText();
        List<TransferFile> stored = transferFileRepository.findByTransferIdOrderByPositionAsc(transferId);
        assertThat(stored).hasSize(2);
        assertThat(stored).allSatisfy(file -> assertThat(fileStorage.exists(file.getStorageKey())).isTrue());

        downloadFile(recipient, transferId, stored.get(0).getId());
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from transfer_downloads where transfer_id = ?", Integer.class, transferId))
                .isEqualTo(1);

        transferRepository.updateExpiry(transferId, Instant.now().minusSeconds(30));
        mockMvc.perform(get("/api/transfers/{id}/files/{fileId}/download", transferId, stored.get(1).getId())
                        .header(HttpHeaders.AUTHORIZATION, recipient.bearer()))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("TRANSFER_EXPIRED"));

        assertThat(transferService.cleanupExpired()).isGreaterThanOrEqualTo(1);
        for (TransferFile file : stored) {
            assertThat(fileStorage.exists(file.getStorageKey())).isFalse();
        }
        assertThat(transferFileRepository.findByTransferIdOrderByPositionAsc(transferId)).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from transfer_downloads where transfer_id = ?", Integer.class, transferId))
                .isZero();
        assertThat(inbox(recipient)).isEmpty();
    }

    @Test
    void legacySingleFileRowStaysDownloadableAsSyntheticFile() throws Exception {
        TestDevice sender = register(unique("LegacySender"));
        TestDevice recipient = register(unique("LegacyRecipient"));
        byte[] content = "stored by an older single-file build\n".getBytes(StandardCharsets.UTF_8);
        String storageKey = fileStorage.store(new ByteArrayInputStream(content));
        String transferId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        // Simulates a row created before transfer_files existed: no child rows.
        transferRepository.save(new Transfer(
                transferId,
                sender.id(),
                TransferType.FILE,
                null,
                "older-file.txt",
                storageKey,
                (long) content.length,
                "text/plain",
                now,
                now.plusSeconds(3600)));
        recipientRepository.save(new TransferRecipient(
                transferId, recipient.id(), Transport.RELAY, RecipientStatus.PENDING, now));

        JsonNode inboxItem = inbox(recipient).get(0);
        assertThat(inboxItem.path("files")).hasSize(1);
        assertThat(inboxItem.path("files").get(0).path("id").asText()).isEqualTo("legacy");
        assertThat(inboxItem.path("files").get(0).path("fileName").asText()).isEqualTo("older-file.txt");
        assertThat(inboxItem.path("files").get(0).path("sizeBytes").asLong()).isEqualTo(content.length);
        assertThat(inboxItem.path("files").get(0).path("contentType").asText()).startsWith("text/plain");
        assertThat(transferFileRepository.findByTransferIdOrderByPositionAsc(transferId)).isEmpty();

        MvcResult legacyDownload = download(recipient, transferId);
        assertThat(legacyDownload.getResponse().getContentAsByteArray()).isEqualTo(content);
        assertThat(legacyDownload.getResponse().getHeader("X-Beam-Delivered")).isEqualTo("true");
        assertThat(statusFor(getTransfer(sender, transferId), recipient.id())).isEqualTo("DOWNLOADED");

        transferRepository.updateExpiry(transferId, Instant.now().minusSeconds(30));
        assertThat(transferService.cleanupExpired()).isGreaterThanOrEqualTo(1);
        assertThat(fileStorage.exists(storageKey)).isFalse();
    }

    // -------------------------------------------------------------- bootstrap / errors

    @Test
    void iceConfigAndErrorsUseStableJsonShapes() throws Exception {
        TestDevice device = register(unique("Config"));

        mockMvc.perform(get("/api/config/ice"))
                .andExpect(status().isUnauthorized());

        JsonNode ice = json(mockMvc.perform(get("/api/config/ice").header(HttpHeaders.AUTHORIZATION, device.bearer()))
                .andExpect(status().isOk()).andReturn());
        assertThat(ice.path("iceServers").isArray()).isTrue();
        assertThat(ice.path("iceServers").size()).isGreaterThanOrEqualTo(1);
        assertThat(ice.path("iceServers").get(0).path("urls").isArray()).isTrue();
        assertThat(ice.path("connectTimeoutMs").asLong()).isEqualTo(3000);
        assertThat(ice.path("chunkSize").asInt()).isEqualTo(65536);
        assertThat(ice.path("maxDirectFileBytes").asLong()).isGreaterThan(0);
        assertThat(ice.path("maxRelayFileBytes").asLong()).isGreaterThan(0);
        assertThat(ice.path("maxTotalFileBytes").asLong()).isEqualTo(10L * 1024 * 1024);
        assertThat(ice.path("maxFilesPerTransfer").asInt()).isEqualTo(10);
        assertThat(ice.path("maxTextLength").asInt()).isEqualTo(200_000);

        mockMvc.perform(get("/api/does-not-exist").header(HttpHeaders.AUTHORIZATION, device.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

        // Static/SPA misses must stay 404 rather than turning into 500s.
        mockMvc.perform(get("/definitely-not-a-static-file.html"))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/devices").header(HttpHeaders.AUTHORIZATION, device.bearer()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));

        mockMvc.perform(post("/api/transfers")
                        .header(HttpHeaders.AUTHORIZATION, device.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    // -------------------------------------------------------------------- helpers

    /**
     * Successful downloads use StreamingResponseBody, which starts Servlet async
     * mode. MockMvc must dispatch the async result before reading the body.
     */
    private MvcResult download(TestDevice viewer, String transferId) throws Exception {
        MvcResult started = mockMvc.perform(get("/api/transfers/{id}/download", transferId)
                        .header(HttpHeaders.AUTHORIZATION, viewer.bearer()))
                .andExpect(request().asyncStarted())
                .andReturn();
        return mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn();
    }

    private MvcResult downloadFile(TestDevice viewer, String transferId, String fileId) throws Exception {
        MvcResult started = mockMvc.perform(
                        get("/api/transfers/{id}/files/{fileId}/download", transferId, fileId)
                                .header(HttpHeaders.AUTHORIZATION, viewer.bearer()))
                .andExpect(request().asyncStarted())
                .andReturn();
        return mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn();
    }

    private JsonNode devices(TestDevice viewer) throws Exception {
        return json(mockMvc.perform(get("/api/devices").header(HttpHeaders.AUTHORIZATION, viewer.bearer()))
                .andExpect(status().isOk()).andReturn());
    }

    private JsonNode inbox(TestDevice device) throws Exception {
        return json(mockMvc.perform(get("/api/inbox").header(HttpHeaders.AUTHORIZATION, device.bearer()))
                .andExpect(status().isOk()).andReturn());
    }

    private JsonNode getTransfer(TestDevice viewer, String transferId) throws Exception {
        return json(mockMvc.perform(get("/api/transfers/{id}", transferId)
                        .header(HttpHeaders.AUTHORIZATION, viewer.bearer()))
                .andExpect(status().isOk()).andReturn());
    }

    private static JsonNode findDevice(JsonNode list, String id) {
        for (JsonNode device : list) {
            if (id.equals(device.path("id").asText())) {
                return device;
            }
        }
        throw new AssertionError("Device " + id + " not present in list");
    }

    private static JsonNode findRecipient(JsonNode transfer, String deviceId) {
        for (JsonNode recipient : transfer.path("recipients")) {
            if (deviceId.equals(recipient.path("deviceId").asText())) {
                return recipient;
            }
        }
        throw new AssertionError("Recipient " + deviceId + " not present in transfer");
    }

    private static String statusFor(JsonNode transfer, String deviceId) {
        return findRecipient(transfer, deviceId).path("status").asText();
    }
}
