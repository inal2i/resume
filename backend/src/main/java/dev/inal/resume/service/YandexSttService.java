package dev.inal.resume.service;

import com.google.protobuf.ByteString;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Metadata;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import yandex.cloud.api.ai.stt.v3.RecognizerGrpc;
import yandex.cloud.api.ai.stt.v3.Stt.Alternative;
import yandex.cloud.api.ai.stt.v3.Stt.AudioChunk;
import yandex.cloud.api.ai.stt.v3.Stt.AudioFormatOptions;
import yandex.cloud.api.ai.stt.v3.Stt.Eou;
import yandex.cloud.api.ai.stt.v3.Stt.EouClassifierOptions;
import yandex.cloud.api.ai.stt.v3.Stt.ExternalEouClassifier;
import yandex.cloud.api.ai.stt.v3.Stt.LanguageRestrictionOptions;
import yandex.cloud.api.ai.stt.v3.Stt.RawAudio;
import yandex.cloud.api.ai.stt.v3.Stt.RecognitionModelOptions;
import yandex.cloud.api.ai.stt.v3.Stt.StreamingOptions;
import yandex.cloud.api.ai.stt.v3.Stt.StreamingRequest;
import yandex.cloud.api.ai.stt.v3.Stt.StreamingResponse;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Потоковое распознавание речи через Yandex SpeechKit Recognizer v3 (gRPC) —
 * https://aistudio.yandex.ru/docs/ru/speechkit/stt-v3/api-ref/grpc/.
 * EOU-классификатор внешний: ESP32 присылает уже законченную фразу целиком,
 * поэтому конец речи форсируется явным {@link Eou}-сообщением сразу после
 * последнего аудио-чанка, а не ожиданием паузы от авто-детектора.
 */
@Service
public class YandexSttService {

    private static final Logger log = LoggerFactory.getLogger(YandexSttService.class);
    private static final String HOST = "stt.api.cloud.yandex.net";
    private static final int PORT = 443;
    private static final int CHUNK_BYTES = 4000;
    private static final long RESPONSE_TIMEOUT_SECONDS = 20;

    @Value("${app.yandex.stt-api-key:}")
    private String apiKey;

    @Value("${app.yandex.stt-lang:ru-RU}")
    private String lang;

    @Value("${app.yandex.stt-sample-rate:16000}")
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

    /** {@code audio} — сырой PCM 16-bit little-endian mono с частотой {@code app.yandex.stt-sample-rate}. */
    public String recognize(byte[] audio) throws Exception {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("YANDEX_STT_API_KEY is not configured");
        }
        log.info("Yandex STT request: {} bytes, sampleRate={}, lang={}", audio.length, sampleRateHertz, lang);

        Metadata metadata = new Metadata();
        metadata.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Api-Key " + apiKey);
        RecognizerGrpc.RecognizerStub stub = RecognizerGrpc.newStub(channel())
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata));

        StringBuilder result = new StringBuilder();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        StreamObserver<StreamingRequest> requestObserver = stub.recognizeStreaming(new StreamObserver<>() {
            @Override
            public void onNext(StreamingResponse response) {
                if (response.getEventCase() == StreamingResponse.EventCase.FINAL) {
                    for (Alternative alt : response.getFinal().getAlternativesList()) {
                        if (!alt.getText().isBlank()) result.append(alt.getText()).append(' ');
                    }
                }
            }

            @Override
            public void onError(Throwable t) {
                failure.set(t);
                done.countDown();
            }

            @Override
            public void onCompleted() {
                done.countDown();
            }
        });

        try {
            requestObserver.onNext(StreamingRequest.newBuilder()
                    .setSessionOptions(StreamingOptions.newBuilder()
                            .setRecognitionModel(RecognitionModelOptions.newBuilder()
                                    .setModel("general")
                                    .setAudioFormat(AudioFormatOptions.newBuilder()
                                            .setRawAudio(RawAudio.newBuilder()
                                                    .setAudioEncoding(RawAudio.AudioEncoding.LINEAR16_PCM)
                                                    .setSampleRateHertz(sampleRateHertz)
                                                    .setAudioChannelCount(1)))
                                    .setLanguageRestriction(LanguageRestrictionOptions.newBuilder()
                                            .setRestrictionType(LanguageRestrictionOptions.LanguageRestrictionType.WHITELIST)
                                            .addLanguageCode(lang))
                                    .setAudioProcessingType(RecognitionModelOptions.AudioProcessingType.REAL_TIME))
                            .setEouClassifier(EouClassifierOptions.newBuilder()
                                    .setExternalClassifier(ExternalEouClassifier.newBuilder())))
                    .build());

            for (int offset = 0; offset < audio.length; offset += CHUNK_BYTES) {
                int len = Math.min(CHUNK_BYTES, audio.length - offset);
                requestObserver.onNext(StreamingRequest.newBuilder()
                        .setChunk(AudioChunk.newBuilder().setData(ByteString.copyFrom(audio, offset, len)))
                        .build());
            }

            requestObserver.onNext(StreamingRequest.newBuilder().setEou(Eou.newBuilder()).build());
            requestObserver.onCompleted();
        } catch (Exception e) {
            requestObserver.onError(e);
            throw e;
        }

        if (!done.await(RESPONSE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Yandex STT streaming timed out");
        }
        if (failure.get() != null) {
            log.error("Yandex STT streaming failed: {}", failure.get().getMessage(), failure.get());
            throw new IllegalStateException("Yandex STT streaming failed: " + failure.get().getMessage(), failure.get());
        }
        String text = result.toString().trim();
        log.info("Yandex STT response: \"{}\"", text);
        return text;
    }
}
