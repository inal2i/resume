package dev.inal.resume.service;

import dev.inal.resume.config.TelegramProperties;
import it.tdlight.Init;
import it.tdlight.Log;
import it.tdlight.Slf4JLogMessageHandler;
import it.tdlight.client.APIToken;
import it.tdlight.client.AuthenticationSupplier;
import it.tdlight.client.InputParameter;
import it.tdlight.client.SimpleTelegramClient;
import it.tdlight.client.SimpleTelegramClientBuilder;
import it.tdlight.client.SimpleTelegramClientFactory;
import it.tdlight.client.TDLibSettings;
import it.tdlight.jni.TdApi;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class TelegramService {

    private static final Logger log = LoggerFactory.getLogger(TelegramService.class);

    private static final ZoneId MSK = ZoneId.of("Europe/Moscow");
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final int SNIPPET_LENGTH = 200;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration AUTH_WAIT = Duration.ofSeconds(45);

    private final TelegramProperties properties;
    private final Map<String, AccountState> states = new ConcurrentHashMap<>();
    private volatile SimpleTelegramClientFactory factory;

    public TelegramService(TelegramProperties properties) {
        this.properties = properties;
    }

    public record AccountInfo(String phone, String description, String status) {}

    public record ChatPreview(String chat, int unread, String lastFrom, String lastMessage, String date) {}

    public record MessagePreview(String from, String text, String date, boolean unread, boolean outgoing) {}

    private static final class AccountState {
        final TelegramProperties.Account cfg;
        volatile SimpleTelegramClient client;
        volatile String status = "NOT_CONNECTED";
        volatile CompletableFuture<String> pendingInput;
        volatile boolean failed;

        AccountState(TelegramProperties.Account cfg) {
            this.cfg = cfg;
        }
    }

    private List<TelegramProperties.Account> configuredAccounts() {
        return properties.accounts().stream()
                .filter(TelegramProperties.Account::configured)
                .toList();
    }

    public List<AccountInfo> listAccounts() {
        return configuredAccounts().stream()
                .map(a -> {
                    AccountState st = states.get(digits(a.phone()));
                    return new AccountInfo(a.phone(), a.description(), st != null ? st.status : "NOT_CONNECTED");
                })
                .toList();
    }

    public List<ChatPreview> getChats(String phone, boolean unreadOnly, int limit) throws Exception {
        SimpleTelegramClient client = readyClient(phone);
        try {
            client.send(new TdApi.LoadChats(new TdApi.ChatListMain(), 100))
                    .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException ignored) {
            // 404 — список чатов уже загружен полностью
        }
        TdApi.Chats chats = client.send(new TdApi.GetChats(new TdApi.ChatListMain(), Math.max(limit * 4, 40)))
                .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);

        Map<Long, String> nameCache = new HashMap<>();
        List<ChatPreview> result = new ArrayList<>();
        for (long chatId : chats.chatIds) {
            if (result.size() >= limit) break;
            TdApi.Chat chat = client.send(new TdApi.GetChat(chatId))
                    .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (unreadOnly && chat.unreadCount == 0) continue;
            TdApi.Message last = chat.lastMessage;
            result.add(new ChatPreview(
                    chat.title,
                    chat.unreadCount,
                    last == null ? "" : last.isOutgoing ? "Инал" : senderName(client, last.senderId, nameCache),
                    last == null ? "" : contentText(last.content),
                    last == null ? "" : formatDate(last.date)));
        }
        return result;
    }

    public List<MessagePreview> getMessages(String phone, String chatQuery, int limit) throws Exception {
        SimpleTelegramClient client = readyClient(phone);
        TdApi.Chats found = client.send(new TdApi.SearchChats(chatQuery, null, 5))
                .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        if (found.chatIds.length == 0) {
            throw new IllegalArgumentException("Чат «" + chatQuery + "» не найден среди диалогов аккаунта " + phone);
        }
        TdApi.Chat chat = client.send(new TdApi.GetChat(found.chatIds[0]))
                .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);

        List<TdApi.Message> history = new ArrayList<>();
        long fromMessageId = 0;
        while (history.size() < limit) {
            TdApi.Messages batch = client
                    .send(new TdApi.GetChatHistory(chat.id, fromMessageId, 0, limit - history.size(), false))
                    .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (batch.messages.length == 0) break;
            history.addAll(Arrays.asList(batch.messages));
            fromMessageId = batch.messages[batch.messages.length - 1].id;
        }

        Map<Long, String> nameCache = new HashMap<>();
        return history.stream().limit(limit)
                .map(m -> new MessagePreview(
                        m.isOutgoing ? "Инал" : senderName(client, m.senderId, nameCache),
                        contentText(m.content),
                        formatDate(m.date),
                        !m.isOutgoing && m.id > chat.lastReadInboxMessageId,
                        m.isOutgoing))
                .toList();
    }

    /**
     * Передаёт TDLib код подтверждения или пароль 2FA, которых он ждёт.
     * Возвращает статус аккаунта после проверки: READY / WAIT_CODE / WAIT_PASSWORD / CONNECTING.
     */
    public String submitAuth(String phone, String value) {
        AccountState st = state(phone);
        CompletableFuture<String> pending = st.pendingInput;
        if (pending == null || pending.isDone()) {
            throw new IllegalStateException("Аккаунт " + st.cfg.phone()
                    + " сейчас не ждёт код или пароль (статус: " + st.status + ")");
        }
        st.pendingInput = null;
        st.status = "CONNECTING";
        pending.complete(value.trim());

        long deadline = System.nanoTime() + AUTH_WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            switch (st.status) {
                case "READY", "WAIT_CODE", "WAIT_PASSWORD" -> {
                    return st.status;
                }
                default -> sleep(200);
            }
        }
        return st.status;
    }

    private SimpleTelegramClient readyClient(String phone) throws InterruptedException {
        AccountState st = state(phone);
        connect(st);
        long deadline = System.nanoTime() + AUTH_WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            if (st.status.startsWith("ERROR")) {
                throw new IllegalStateException("Ошибка подключения к Telegram-аккаунту "
                        + st.cfg.phone() + ": " + st.status);
            }
            switch (st.status) {
                case "READY" -> {
                    return st.client;
                }
                case "WAIT_CODE" -> throw new IllegalStateException("Аккаунт " + st.cfg.phone()
                        + " ждёт код подтверждения из Telegram: попроси у Инала код "
                        + "и передай его через submitTelegramAuth");
                case "WAIT_PASSWORD" -> throw new IllegalStateException("Аккаунт " + st.cfg.phone()
                        + " ждёт пароль двухфакторной аутентификации: попроси его у Инала "
                        + "и передай через submitTelegramAuth");
                default -> Thread.sleep(200);
            }
        }
        throw new IllegalStateException("Не удалось подключиться к Telegram-аккаунту "
                + st.cfg.phone() + " (статус: " + st.status + ")");
    }

    private AccountState state(String phone) {
        String digits = digits(phone);
        TelegramProperties.Account cfg = configuredAccounts().stream()
                .filter(a -> digits(a.phone()).equals(digits))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Неизвестный аккаунт: " + phone
                        + ". Доступные: " + configuredAccounts().stream()
                        .map(TelegramProperties.Account::phone).toList()));
        return states.computeIfAbsent(digits, d -> new AccountState(cfg));
    }

    private void connect(AccountState st) {
        synchronized (st) {
            if (st.client != null && !st.failed) return;
            if (st.client != null) {
                // дождаться реального закрытия, иначе новый клиент не захватит td.binlog
                try {
                    st.client.closeAsync().get(15, TimeUnit.SECONDS);
                } catch (Exception e) {
                    if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                    log.warn("Failed to close stale Telegram client for {}: {}", st.cfg.phone(), e.getMessage());
                }
                st.client = null;
            }
            st.failed = false;
            ensureFactory();
            APIToken token = new APIToken(Integer.parseInt(st.cfg.apiId().trim()), st.cfg.apiHash().trim());
            TDLibSettings settings = TDLibSettings.create(token);
            Path base = Path.of(properties.sessionDir(), digits(st.cfg.phone()));
            settings.setDatabaseDirectoryPath(base.resolve("data"));
            settings.setDownloadedFilesDirectoryPath(base.resolve("downloads"));

            // колбэки могут прилетать и от заменённого клиента — игнорируем их через self-guard
            AtomicReference<SimpleTelegramClient> self = new AtomicReference<>();
            SimpleTelegramClientBuilder builder = factory.builder(settings);
            builder.setClientInteraction((parameter, info) -> {
                if (st.client != self.get()) return CompletableFuture.completedFuture("");
                return onParameterRequest(st, parameter);
            });
            builder.addUpdateHandler(TdApi.UpdateAuthorizationState.class, update -> {
                if (st.client != self.get()) return;
                onAuthorizationState(st, update);
            });
            builder.addDefaultExceptionHandler(t -> {
                if (st.client != self.get()) return;
                log.error("Telegram client error for {}: {}", st.cfg.phone(), t.getMessage(), t);
                st.status = "ERROR: " + t.getMessage();
                st.failed = true;
            });
            st.status = "CONNECTING";
            SimpleTelegramClient client = builder.build(AuthenticationSupplier.user(st.cfg.phone()));
            self.set(client);
            st.client = client;
            log.info("Telegram client created for {}", st.cfg.phone());
        }
    }

    private CompletableFuture<String> onParameterRequest(AccountState st, InputParameter parameter) {
        switch (parameter) {
            case ASK_CODE -> st.status = "WAIT_CODE";
            case ASK_PASSWORD -> st.status = "WAIT_PASSWORD";
            default -> {
                return CompletableFuture.completedFuture("");
            }
        }
        log.info("Telegram account {} requires input: {}", st.cfg.phone(), parameter);
        st.pendingInput = new CompletableFuture<>();
        return st.pendingInput;
    }

    private void onAuthorizationState(AccountState st, TdApi.UpdateAuthorizationState update) {
        TdApi.AuthorizationState state = update.authorizationState;
        if (state instanceof TdApi.AuthorizationStateReady) {
            st.status = "READY";
            log.info("Telegram account {} authorized", st.cfg.phone());
        } else if (state instanceof TdApi.AuthorizationStateClosed) {
            st.status = "NOT_CONNECTED";
            st.client = null;
        }
    }

    private synchronized void ensureFactory() {
        if (factory != null) return;
        try {
            Init.init();
            Log.setLogMessageHandler(1, new Slf4JLogMessageHandler());
        } catch (Throwable t) {
            throw new IllegalStateException("Не удалось загрузить нативную библиотеку TDLib: " + t.getMessage(), t);
        }
        factory = new SimpleTelegramClientFactory();
    }

    private String senderName(SimpleTelegramClient client, TdApi.MessageSender sender, Map<Long, String> cache) {
        try {
            if (sender instanceof TdApi.MessageSenderUser u) {
                String cached = cache.get(u.userId);
                if (cached != null) return cached;
                TdApi.User user = client.send(new TdApi.GetUser(u.userId))
                        .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                String name = (user.firstName + " " + user.lastName).trim();
                if (user.usernames != null && user.usernames.activeUsernames.length > 0) {
                    name += " (@" + user.usernames.activeUsernames[0] + ")";
                }
                cache.put(u.userId, name);
                return name;
            }
            if (sender instanceof TdApi.MessageSenderChat c) {
                String cached = cache.get(c.chatId);
                if (cached != null) return cached;
                TdApi.Chat chat = client.send(new TdApi.GetChat(c.chatId))
                        .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                cache.put(c.chatId, chat.title);
                return chat.title;
            }
        } catch (Exception ignored) {}
        return "";
    }

    private String contentText(TdApi.MessageContent content) {
        if (content instanceof TdApi.MessageText t) return trim(t.text.text);
        if (content instanceof TdApi.MessagePhoto p) return trim("[фото] " + p.caption.text);
        if (content instanceof TdApi.MessageVideo v) return trim("[видео] " + v.caption.text);
        if (content instanceof TdApi.MessageAnimation a) return trim("[GIF] " + a.caption.text);
        if (content instanceof TdApi.MessageDocument d) return trim("[файл " + d.document.fileName + "] " + d.caption.text);
        if (content instanceof TdApi.MessageVoiceNote) return "[голосовое сообщение]";
        if (content instanceof TdApi.MessageVideoNote) return "[видеосообщение]";
        if (content instanceof TdApi.MessageSticker s) return "[стикер " + s.sticker.emoji + "]";
        if (content instanceof TdApi.MessageCall) return "[звонок]";
        return "[" + content.getClass().getSimpleName().replaceFirst("^Message", "").toLowerCase() + "]";
    }

    private String formatDate(int unixSeconds) {
        return Instant.ofEpochSecond(unixSeconds).atZone(MSK).format(FMT);
    }

    private String trim(String text) {
        String clean = text.replaceAll("[\\s\\u00A0]+", " ").trim();
        return clean.length() > SNIPPET_LENGTH ? clean.substring(0, SNIPPET_LENGTH) + "…" : clean;
    }

    private static String digits(String phone) {
        return phone.replaceAll("\\D", "");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @PreDestroy
    public void shutdown() {
        states.values().forEach(st -> {
            CompletableFuture<String> pending = st.pendingInput;
            if (pending != null) pending.cancel(true);
            SimpleTelegramClient client = st.client;
            if (client != null) {
                try {
                    client.sendClose();
                } catch (Exception ignored) {}
            }
        });
        if (factory != null) factory.close();
    }
}
