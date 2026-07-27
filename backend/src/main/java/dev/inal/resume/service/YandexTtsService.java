package dev.inal.resume.service;

import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import yandex.cloud.api.ai.tts.v3.SynthesizerGrpc;
import yandex.cloud.api.ai.tts.v3.Tts.AudioFormatOptions;
import yandex.cloud.api.ai.tts.v3.Tts.Hints;
import yandex.cloud.api.ai.tts.v3.Tts.RawAudio;
import yandex.cloud.api.ai.tts.v3.Tts.UtteranceSynthesisRequest;
import yandex.cloud.api.ai.tts.v3.Tts.UtteranceSynthesisResponse;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Синтез речи через Yandex SpeechKit TTS v3 (gRPC) —
 * https://aistudio.yandex.ru/docs/ru/speechkit/tts/api-ref/grpc/. Возвращает
 * сырой PCM 16-bit little-endian mono, чтобы ESP32S3 мог сразу проигрывать
 * результат через I2S без декодирования контейнера.
 */
@Service
public class YandexTtsService {

    private static final Logger log = LoggerFactory.getLogger(YandexTtsService.class);
    private static final String HOST = "tts.api.cloud.yandex.net";
    private static final int PORT = 443;
    private static final long RESPONSE_TIMEOUT_SECONDS = 20;
    private static final int MAX_TEXT_LENGTH = 5000;
    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile("(?<=[.!?…])\\s+");

    @Value("${app.yandex.tts-api-key:}")
    private String apiKey;

    @Value("${app.yandex.tts-voice:jane}")
    private String voice;

    @Value("${app.yandex.tts-sample-rate:16000}")
    private int sampleRateHertz;

    private volatile ManagedChannel channel;

    private ManagedChannel channel() {
        ManagedChannel current = channel;
        if (current == null || current.isShutdown()) {
            synchronized (this) {
                if (channel == null || channel.isShutdown()) {
                    channel = ManagedChannelBuilder.forAddress(HOST, PORT).useTransportSecurity().build();
                }
                current = channel;
            }
        }
        return current;
    }

    @PreDestroy
    public void shutdown() {
        if (channel != null) channel.shutdownNow();
    }

    public int getSampleRateHertz() {
        return sampleRateHertz;
    }

    /** Возвращает сырой PCM 16-bit little-endian mono с частотой {@link #getSampleRateHertz()}. */
    public byte[] synthesize(String text) throws Exception {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("YANDEX_TTS_API_KEY is not configured");
        }
        if (text == null || text.isBlank()) {
            return new byte[0];
        }

        List<String> chunks = splitIntoChunks(text);
        if (chunks.size() == 1) {
            return synthesizeChunk(chunks.get(0));
        }

        log.info("Yandex TTS request ({} chars) exceeds limit, split into {} chunks", text.length(), chunks.size());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String chunk : chunks) {
            out.write(synthesizeChunk(chunk));
        }
        return out.toByteArray();
    }

    /**
     * Разбивает текст на части не длиннее {@link #MAX_TEXT_LENGTH} символов по границам предложений,
     * чтобы не обрывать синтез посреди слова. Предложение длиннее лимита режется по длине как fallback.
     */
    private List<String> splitIntoChunks(String text) {
        if (text.length() <= MAX_TEXT_LENGTH) {
            return List.of(text);
        }

        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String sentence : SENTENCE_BOUNDARY.split(text)) {
            while (sentence.length() > MAX_TEXT_LENGTH) {
                if (current.length() > 0) {
                    chunks.add(current.toString());
                    current.setLength(0);
                }
                chunks.add(sentence.substring(0, MAX_TEXT_LENGTH));
                sentence = sentence.substring(MAX_TEXT_LENGTH);
            }
            int extra = current.length() > 0 ? 1 : 0;
            if (current.length() + extra + sentence.length() > MAX_TEXT_LENGTH) {
                chunks.add(current.toString());
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append(' ');
            }
            current.append(sentence);
        }
        if (current.length() > 0) {
            chunks.add(current.toString());
        }
        return chunks;
    }

    private byte[] synthesizeChunk(String text) throws Exception {
        log.info("Yandex TTS request ({} chars, voice={}): \"{}\"", text.length(), voice, text);

        Metadata metadata = new Metadata();
        metadata.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Api-Key " + apiKey);
        SynthesizerGrpc.SynthesizerBlockingStub stub = SynthesizerGrpc.newBlockingStub(channel())
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata))
                .withDeadlineAfter(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        // Без unsafe_mode лимит UtteranceSynthesis — 250 символов и 24 секунды;
        // с unsafe_mode — 5000 символов, под который и рассчитан splitIntoChunks.
        UtteranceSynthesisRequest request = UtteranceSynthesisRequest.newBuilder()
                .setText(text)
                .setUnsafeMode(true)
                .addHints(Hints.newBuilder().setVoice(voice))
                .setOutputAudioSpec(AudioFormatOptions.newBuilder()
                        .setRawAudio(RawAudio.newBuilder()
                                .setAudioEncoding(RawAudio.AudioEncoding.LINEAR16_PCM)
                                .setSampleRateHertz(sampleRateHertz)))
                .build();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            Iterator<UtteranceSynthesisResponse> responses = stub.utteranceSynthesis(request);
            while (responses.hasNext()) {
                responses.next().getAudioChunk().getData().writeTo(out);
            }
        } catch (Exception e) {
            log.error("Yandex TTS synthesis failed: {}", e.getMessage(), e);
            throw new IllegalStateException("Yandex TTS synthesis failed: " + e.getMessage(), e);
        }
        byte[] result = out.toByteArray();
        log.info("Yandex TTS response: {} bytes audio", result.length);
        return result;
    }
}
