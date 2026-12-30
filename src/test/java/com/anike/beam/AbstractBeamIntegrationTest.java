package com.anike.beam;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anike.beam.storage.FileStorage;
import com.anike.beam.transfer.TransferFileRepository;
import com.anike.beam.transfer.TransferRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractBeamIntegrationTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected TransferRepository transferRepository;

    @Autowired
    protected TransferFileRepository transferFileRepository;

    @Autowired
    protected FileStorage fileStorage;

    @LocalServerPort
    protected int port;

    protected record TestDevice(String id, String token, String name) {
        public String bearer() {
            return "Bearer " + token;
        }
    }

    @AfterEach
    void resetPresence() {
        // Tests own their sessions; this hook exists for subclasses that need cleanup.
    }

    protected static String unique(String base) {
        return base + "-" + UUID.randomUUID().toString().substring(0, 6);
    }

    protected TestDevice register(String name) throws Exception {
        return register(name, "127.0.0.1");
    }

    protected TestDevice register(String name, String remoteAddress) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/devices/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", name)))
                        .with(request -> {
                            request.setRemoteAddr(remoteAddress);
                            return request;
                        }))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return new TestDevice(json.path("device").path("id").asText(), json.path("token").asText(), name);
    }

    protected MvcResult postText(TestDevice sender, String text, String... recipientIds) throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/api/transfers");
        request.param("type", "TEXT");
        request.param("text", text);
        if (recipientIds != null && recipientIds.length > 0) {
            request.param("recipientIds", recipientIds);
        }
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, sender.bearer())).andReturn();
    }

    protected MvcResult postFile(
            TestDevice sender, String fileName, String contentType, byte[] content, String... recipientIds)
            throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", fileName, contentType, content);
        MockMultipartHttpServletRequestBuilder request = multipart("/api/transfers");
        request.param("type", "FILE");
        if (recipientIds != null && recipientIds.length > 0) {
            request.param("recipientIds", recipientIds);
        }
        request.file(file);
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, sender.bearer())).andReturn();
    }

    protected MvcResult postFiles(
            TestDevice sender, List<MockMultipartFile> files, String... recipientIds)
            throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/api/transfers");
        request.param("type", "FILE");
        if (recipientIds != null && recipientIds.length > 0) {
            request.param("recipientIds", recipientIds);
        }
        for (MockMultipartFile file : files) {
            request.file(file);
        }
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, sender.bearer())).andReturn();
    }

    protected static MockMultipartFile upload(String fileName, String contentType, byte[] content) {
        return new MockMultipartFile("files", fileName, contentType, content);
    }

    protected JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    protected static void await(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        if (!condition.getAsBoolean()) {
            throw new AssertionError("Condition was not met within " + timeout);
        }
    }
}
