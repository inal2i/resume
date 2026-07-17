package dev.inal.resume.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.inal.resume.config.MaxProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Клиент приватного WebSocket-API мессенджера MAX (тот же протокол, что использует web.max.ru).
 * Авторизация — по токену из localStorage веб-версии (ключ __oneme_auth), задаётся в application.yml.
 * Каждый аккаунт держит собственное соединение с heartbeat; при обрыве переподключается по требованию.
 */
@Service
public class MaxService {

    private static final Logger log = LoggerFactory.getLogger(MaxService.class);

    private static final String WS_URL = "wss://ws-api.oneme.ru/websocket";
    private static final String ORIGIN = "https://web.max.ru";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:141.0) Gecko/20100101 Firefox/141.0";

    private static final int PROTOCOL_VERSION = 11;
    private static final int CMD_REQUEST = 0;
    private static final int CMD_RESPONSE = 1;

    private static final int OP_HEARTBEAT = 1;
    private static final int OP_HANDSHAKE = 6;
    private static final int OP_CONTACT_INFO = 32;
    private static final int OP_GET_HISTORY = 49;
    private static final int OP_AUTHENTICATE = 19;

    private static final ZoneId MSK = ZoneId.of("Europe/Moscow");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final int SNIPPET_LENGTH = 200;
    private static final int CHATS_SYNC_COUNT = 50;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(15);

    private final MaxProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "max-heartbeat");
                t.setDaemon(true);
                return t;
            });
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public MaxService(MaxProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
    }

    public record AccountInfo(String phone, String description) {}

    public record ChatPreview(String chat, int unread, String lastFrom, String lastMessage, String date) {}

    public record MessagePreview(String from, String text, String date, boolean unread, boolean outgoing) {}

    private static final class Session {
        final MaxProperties.Account cfg;
        final Object lock = new Object();
        final Object sendLock = new Object();
        final AtomicInteger seq = new AtomicInteger();
        final Map<Integer, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
        final Map<Long, String> nameCache = new ConcurrentHashMap<>();
        final StringBuilder buffer = new StringBuilder();
        volatile WebSocket ws;
        volatile boolean authenticated;
        volatile long selfId;
        volatile List<JsonNode> chats = List.of();
        volatile ScheduledFuture<?> heartbeat;

        Session(MaxProperties.Account cfg) {
            this.cfg = cfg;
        }
    }

    private List<MaxProperties.Account> configuredAccounts() {
        return properties.accounts().stream()
                .filter(MaxProperties.Account::configured)
                .toList();
    }

    public List<AccountInfo> listAccounts() {
        return configuredAccounts().stream()
                .map(a -> new AccountInfo(a.phone(), a.description()))
                .toList();
    }

    public List<ChatPreview> getChats(String phone, boolean unreadOnly, int limit) throws Exception {
        Session session = ready(phone);
        List<JsonNode> chats = new ArrayList<>(session.chats);
        chats.sort(Comparator.comparingLong(this::lastEventTime).reversed());

        List<ChatPreview> result = new ArrayList<>();
        for (JsonNode chat : chats) {
            if (result.size() >= limit) break;
            int unread = chat.path("newMessages").asInt(0);
            if (unreadOnly && unread == 0) continue;

            JsonNode last = chat.get("lastMessage");
            long lastFromId = last != null ? last.path("sender").asLong(0) : 0;
            long time = last != null && last.hasNonNull("time")
                    ? last.path("time").asLong()
                    : lastEventTime(chat);
            result.add(new ChatPreview(
                    chatTitle(session, chat),
                    unread,
                    last == null ? "" : contactName(session, lastFromId),
                    last == null ? "" : messageText(last),
                    time > 0 ? formatDate(time) : ""));
        }
        return result;
    }

    public List<MessagePreview> getMessages(String phone, String chatQuery, int limit) throws Exception {
        Session session = ready(phone);
        JsonNode chat = findChat(session, chatQuery);
        if (chat == null) {
            throw new IllegalArgumentException("Чат «" + chatQuery + "» не найден среди диалогов аккаунта " + phone);
        }
        long chatId = chat.path("id").asLong();
        int unreadCount = chat.path("newMessages").asInt(0);

        ObjectNode payload = mapper.createObjectNode();
        payload.put("chatId", chatId);
        payload.put("from", System.currentTimeMillis());
        payload.put("forward", 0);
        payload.put("backward", limit);
        payload.put("getMessages", true);
        JsonNode response = call(session, OP_GET_HISTORY, payload);

        JsonNode messages = response.path("messages");
        List<JsonNode> ordered = new ArrayList<>();
        if (messages.isArray()) messages.forEach(ordered::add);
        // сервер отдаёт от старых к новым — разворачиваем к «от новых к старым»
        ordered.sort(Comparator.comparingLong((JsonNode m) -> m.path("time").asLong()).reversed());

        List<MessagePreview> result = new ArrayList<>();
        int inboundSeen = 0;
        for (JsonNode m : ordered) {
            if (result.size() >= limit) break;
            long senderId = m.path("sender").asLong(0);
            boolean outgoing = senderId == session.selfId;
            boolean unread = false;
            if (!outgoing) {
                unread = inboundSeen < unreadCount;
                inboundSeen++;
            }
            result.add(new MessagePreview(
                    outgoing ? "Инал" : contactName(session, senderId),
                    messageText(m),
                    formatDate(m.path("time").asLong()),
                    unread,
                    outgoing));
        }
        return result;
    }

    private JsonNode findChat(Session session, String query) {
        String needle = query.trim().toLowerCase();
        JsonNode exact = null;
        JsonNode partial = null;
        for (JsonNode chat : session.chats) {
            String title = chatTitle(session, chat).toLowerCase();
            if (title.equals(needle)) {
                exact = chat;
                break;
            }
            if (partial == null && !needle.isBlank() && title.contains(needle)) {
                partial = chat;
            }
        }
        return exact != null ? exact : partial;
    }

    // --- соединение и авторизация ---

    private Session ready(String phone) throws Exception {
        Session session = state(phone);
        synchronized (session.lock) {
            if (session.authenticated && session.ws != null) return session;
            connect(session);
            handshake(session);
            authenticate(session);
            session.authenticated = true;
            startHeartbeat(session);
        }
        return session;
    }

    private Session state(String phone) {
        String digits = digits(phone);
        MaxProperties.Account cfg = configuredAccounts().stream()
                .filter(a -> digits(a.phone()).equals(digits))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Неизвестный аккаунт: " + phone
                        + ". Доступные: " + configuredAccounts().stream()
                        .map(MaxProperties.Account::phone).toList()));
        return sessions.computeIfAbsent(digits, d -> new Session(cfg));
    }

    private void connect(Session session) throws Exception {
        closeQuietly(session);
        session.pending.clear();
        session.buffer.setLength(0);
        session.nameCache.clear();
        session.ws = httpClient.newWebSocketBuilder()
                .header("Origin", ORIGIN)
                .header("User-Agent", USER_AGENT)
                .connectTimeout(CONNECT_TIMEOUT)
                .buildAsync(URI.create(WS_URL), new MaxListener(session))
                .get(CONNECT_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        log.info("MAX websocket connected for {}", session.cfg.phone());
    }

    private void handshake(Session session) throws Exception {
        ObjectNode userAgent = mapper.createObjectNode();
        userAgent.put("deviceType", "WEB");
        userAgent.put("locale", "ru");
        userAgent.put("deviceLocale", "ru");
        userAgent.put("osVersion", "Windows");
        userAgent.put("deviceName", "Firefox");
        userAgent.put("headerUserAgent", USER_AGENT);
        userAgent.put("appVersion", "25.7.13");
        userAgent.put("screen", "1080x1920 1.0x");
        userAgent.put("timezone", "Europe/Moscow");

        ObjectNode payload = mapper.createObjectNode();
        payload.set("userAgent", userAgent);
        payload.put("deviceId", "resume-secretary-" + digits(session.cfg.phone()));
        call(session, OP_HANDSHAKE, payload);
    }

    private void authenticate(Session session) throws Exception {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("interactive", true);
        payload.put("token", session.cfg.token());
        payload.put("chatsSync", 0);
        payload.put("contactsSync", 0);
        payload.put("presenceSync", 0);
        payload.put("draftsSync", 0);
        payload.put("chatsCount", CHATS_SYNC_COUNT);
        JsonNode response = call(session, OP_AUTHENTICATE, payload);

        if (response.hasNonNull("error")) {
            session.authenticated = false;
            throw new IllegalStateException("Ошибка авторизации в MAX для " + session.cfg.phone()
                    + ": " + response.path("error").asText() + ". Возможно, токен устарел — "
                    + "обнови его из localStorage web.max.ru (ключ __oneme_auth)");
        }

        session.selfId = response.path("profile").path("contact").path("id").asLong(0);
        List<JsonNode> chats = new ArrayList<>();
        JsonNode chatsNode = response.path("chats");
        if (chatsNode.isArray()) chatsNode.forEach(chats::add);
        session.chats = chats;
        log.info("MAX authenticated for {}: selfId={}, {} chat(s)",
                session.cfg.phone(), session.selfId, chats.size());
    }

    private void startHeartbeat(Session session) {
        ScheduledFuture<?> existing = session.heartbeat;
        if (existing != null) existing.cancel(false);
        session.heartbeat = scheduler.scheduleAtFixedRate(() -> {
            WebSocket ws = session.ws;
            if (ws == null) return;
            try {
                ObjectNode heartbeat = frame(session.seq.getAndIncrement(), OP_HEARTBEAT,
                        mapper.createObjectNode().put("interactive", false));
                sendRaw(session, heartbeat);
            } catch (Exception e) {
                log.warn("MAX heartbeat failed for {}: {}", session.cfg.phone(), e.getMessage());
                session.authenticated = false;
            }
        }, HEARTBEAT_INTERVAL.toSeconds(), HEARTBEAT_INTERVAL.toSeconds(), TimeUnit.SECONDS);
    }

    // --- обмен командами ---

    private JsonNode call(Session session, int opcode, JsonNode payload) throws Exception {
        int seq = session.seq.getAndIncrement();
        ObjectNode frame = frame(seq, opcode, payload);
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        session.pending.put(seq, future);
        try {
            sendRaw(session, frame);
            return future.get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            session.authenticated = false;
            throw e;
        } finally {
            session.pending.remove(seq);
        }
    }

    private ObjectNode frame(int seq, int opcode, JsonNode payload) {
        ObjectNode frame = mapper.createObjectNode();
        frame.put("ver", PROTOCOL_VERSION);
        frame.put("cmd", CMD_REQUEST);
        frame.put("seq", seq);
        frame.put("opcode", opcode);
        frame.set("payload", payload);
        return frame;
    }

    private void sendRaw(Session session, JsonNode frame) throws Exception {
        WebSocket ws = session.ws;
        if (ws == null) throw new IllegalStateException("Нет соединения с MAX");
        String text = mapper.writeValueAsString(frame);
        synchronized (session.sendLock) {
            // WebSocket не допускает пересекающихся sendText — сериализуем отправку
            ws.sendText(text, true).get(10, TimeUnit.SECONDS);
        }
    }

    private final class MaxListener implements WebSocket.Listener {
        private final Session session;

        MaxListener(Session session) {
            this.session = session;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            session.buffer.append(data);
            if (last) {
                String message = session.buffer.toString();
                session.buffer.setLength(0);
                process(message);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            log.info("MAX websocket closed for {}: {} {}", session.cfg.phone(), statusCode, reason);
            session.authenticated = false;
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            log.warn("MAX websocket error for {}: {}", session.cfg.phone(), error.getMessage());
            session.authenticated = false;
        }

        private void process(String message) {
            try {
                JsonNode node = mapper.readTree(message);
                if (node.path("cmd").asInt() != CMD_RESPONSE) return;
                int seq = node.path("seq").asInt(-1);
                CompletableFuture<JsonNode> future = session.pending.remove(seq);
                if (future != null) future.complete(node.path("payload"));
            } catch (Exception e) {
                log.warn("MAX failed to parse frame for {}: {}", session.cfg.phone(), e.getMessage());
            }
        }
    }

    // --- разрешение имён и текстов ---

    private String contactName(Session session, long userId) {
        if (userId == 0) return "";
        if (userId == session.selfId) return "Инал";
        String cached = session.nameCache.get(userId);
        if (cached != null) return cached;
        try {
            ArrayNode ids = mapper.createArrayNode();
            ids.add(userId);
            JsonNode payload = mapper.createObjectNode().set("contactIds", ids);
            JsonNode response = call(session, OP_CONTACT_INFO, payload);
            JsonNode contacts = response.path("contacts");
            if (contacts.isArray() && !contacts.isEmpty()) {
                String name = extractName(contacts.get(0));
                if (!name.isBlank()) {
                    session.nameCache.put(userId, name);
                    return name;
                }
            }
        } catch (Exception e) {
            log.debug("MAX failed to resolve contact {}: {}", userId, e.getMessage());
        }
        return "ID " + userId;
    }

    private String extractName(JsonNode contact) {
        JsonNode names = contact.path("names");
        if (names.isArray() && !names.isEmpty()) {
            JsonNode first = names.get(0);
            String name = first.path("name").asText("");
            if (!name.isBlank()) return name;
            String composed = (first.path("firstName").asText("") + " "
                    + first.path("lastName").asText("")).trim();
            if (!composed.isBlank()) return composed;
        }
        return "";
    }

    private String chatTitle(Session session, JsonNode chat) {
        String title = chat.path("title").asText("");
        if (!title.isBlank()) return title;
        if ("DIALOG".equals(chat.path("type").asText())) {
            long other = otherParticipant(session, chat);
            if (other != 0) return contactName(session, other);
        }
        return "Диалог " + chat.path("id").asText("");
    }

    private long otherParticipant(Session session, JsonNode chat) {
        JsonNode participants = chat.path("participants");
        if (participants.isObject()) {
            var fields = participants.fieldNames();
            while (fields.hasNext()) {
                long id = parseLong(fields.next());
                if (id != 0 && id != session.selfId) return id;
            }
        }
        return 0;
    }

    private String messageText(JsonNode message) {
        String text = message.path("text").asText("");
        if (!text.isBlank()) return trim(text);
        JsonNode attaches = message.path("attaches");
        if (attaches.isArray() && !attaches.isEmpty()) {
            String type = attaches.get(0).path("_type").asText(attaches.get(0).path("type").asText("вложение"));
            return "[" + type.toLowerCase() + "]";
        }
        return "";
    }

    private long lastEventTime(JsonNode chat) {
        return chat.path("lastEventTime").asLong(0);
    }

    private String formatDate(long unixMillis) {
        if (unixMillis <= 0) return "";
        return Instant.ofEpochMilli(unixMillis).atZone(MSK).format(FMT);
    }

    private String trim(String text) {
        String clean = text.replaceAll("[\\s\\u00A0]+", " ").trim();
        return clean.length() > SNIPPET_LENGTH ? clean.substring(0, SNIPPET_LENGTH) + "…" : clean;
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String digits(String phone) {
        return phone.replaceAll("\\D", "");
    }

    private void closeQuietly(Session session) {
        WebSocket ws = session.ws;
        session.ws = null;
        session.authenticated = false;
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "reconnect");
            } catch (Exception ignored) {
            }
            ws.abort();
        }
    }

    @PreDestroy
    public void shutdown() {
        sessions.values().forEach(session -> {
            ScheduledFuture<?> heartbeat = session.heartbeat;
            if (heartbeat != null) heartbeat.cancel(false);
            closeQuietly(session);
        });
        scheduler.shutdownNow();
    }
}
