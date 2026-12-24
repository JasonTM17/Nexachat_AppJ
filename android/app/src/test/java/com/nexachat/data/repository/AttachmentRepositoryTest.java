package com.nexachat.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import androidx.annotation.NonNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.media.EncryptedAttachmentStore;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.media.MediaCacheConfig;
import com.nexachat.core.media.UploadVideoFixture;
import com.nexachat.core.media.VideoCompressor;
import com.nexachat.core.network.api.AttachmentApi;
import com.nexachat.core.network.client.PresignDirectUploader;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.FinalizeUploadRequest;
import com.nexachat.core.network.dto.PresignUploadRequest;
import com.nexachat.core.network.dto.PresignUploadResponse;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.ResponseBody;
import okhttp3.RequestBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.data.model.AttachmentUploadEvent;
import com.nexachat.data.support.AccountDataCleaner;
import com.nexachat.data.support.InboxReadWatermarkCache;
import com.nexachat.data.support.LocalAttachment;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.data.sync.OfflineOutboxScheduler;
/**
 * Upload/download transport coverage: progress is strictly non-decreasing
 * and clamps at 1f, the 25 MB guard fails typed before the wire, HTTP errors
 * map to ApiError, and the dto lands intact.
 *
 * <p>The resolver side is mocked Context/ContentResolver (JVM tests have no
 * Android runtime); the API side is Mockito {@link Response}s.
 */
public final class AttachmentRepositoryTest {

    private final AttachmentApi attachmentApi = mock(AttachmentApi.class);
    private final Context context = mock(Context.class);
    private final ContentResolver resolver = mock(ContentResolver.class);
    private final Uri uri = mock(Uri.class);

    private AttachmentRepository repository;
    private ImageCompressor compressor;
    private SecretKey storeKey;

    private final AttachmentDto dto = new AttachmentDto("att-1", "pic.png", "image/png", 4L);

    @Before
    public void setUp() throws Exception {
        File temporaryDirectory = Files.createTempDirectory("nexa-image-test").toFile();
        compressor = new ImageCompressor(new FailingImageBackend(), temporaryDirectory);
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        storeKey = generator.generateKey();
        repository = new AttachmentRepository(attachmentApi, context, compressor,
                EncryptedAttachmentStore.withSecretKey(storeKey));
    }

    @Test
    public void uploadEmitsMonotonicProgressEndingAtOneThenTheDto() throws Exception {
        byte[] bytes = "0123456789".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        stubResolver(bytes, "image/png", bytes.length);
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> partCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        when(attachmentApi.upload(
                partCaptor.capture(), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenAnswer(invocation -> {
            // Drive the real ProgressRequestBody so intermediate fractions fire.
            partCaptor.getValue().body().writeTo(new Buffer());
            return Response.success(dto);
        });

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        java.util.ArrayList<AttachmentUploadEvent.Progress> progress = new java.util.ArrayList<>();
        for (AttachmentUploadEvent event : events) {
            if (event instanceof AttachmentUploadEvent.Progress item) {
                progress.add(item);
            }
        }
        assertTrue(!progress.isEmpty());
        assertEquals(0f, progress.get(0).getFraction(), 0.0001f);
        assertEquals(1f, progress.get(progress.size() - 1).getFraction(), 0.0001f);
        for (int index = 1; index < progress.size(); index++) {
            assertTrue(progress.get(index).getFraction() >= progress.get(index - 1).getFraction());
        }
        assertEquals(new AttachmentUploadEvent.Uploaded(dto), events.get(events.size() - 1));
    }

    @Test
    public void voiceUploadSendsRecordedDurationAsMilliseconds() throws Exception {
        byte[] bytes = new byte[] {1, 2, 3, 4};
        stubResolver(bytes, "audio/mp4", bytes.length);
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> fileCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        ArgumentCaptor<RequestBody> durationCaptor = ArgumentCaptor.forClass(RequestBody.class);
        when(attachmentApi.upload(fileCaptor.capture(), durationCaptor.capture(), isNull()))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenReturn(Response.success(dto.withMimeType("audio/mp4")));

        List<AttachmentUploadEvent> events = await(repository.upload(uri, "audio/mp4", 3_200L).test());
        assertTrue(events.get(events.size() - 1) instanceof AttachmentUploadEvent.Uploaded);
        verify(attachmentApi).upload(
                any(MultipartBody.Part.class), durationCaptor.capture(), isNull());

        assertEquals("audio/mp4", fileCaptor.getValue().body().contentType().toString());
        assertTrue(durationCaptor.getValue().contentType().toString().startsWith("text/plain"));
        Buffer body = new Buffer();
        durationCaptor.getValue().writeTo(body);
        assertEquals("3200", body.readUtf8());
    }

    @Test
    public void uploadReadsResolverStreamAwayFromCallerDispatcher() throws Exception {
        byte[] bytes = new byte[] {1, 2, 3, 4};
        stubResolver(bytes, "video/mp4", bytes.length);
        Thread callerThread = Thread.currentThread();
        AtomicReference<Thread> readerThread = new AtomicReference<>();
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(bytes) {
            @Override
            public int read(byte[] buffer, int offset, int length) {
                readerThread.set(Thread.currentThread());
                return super.read(buffer, offset, length);
            }
        });
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> partCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        when(attachmentApi.upload(
                partCaptor.capture(), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenAnswer(invocation -> {
            partCaptor.getValue().body().writeTo(new Buffer());
            return Response.success(dto.withMimeType("video/mp4"));
        });

        await(repository.upload(uri).test());

        assertTrue(readerThread.get() != null);
        assertNotSame(callerThread, readerThread.get());
        verify(attachmentApi).upload(any(MultipartBody.Part.class), isNull(), isNull());
    }

    @Test
    public void imageUploadAddsBlurHashAndUsesCompressedMimeAndFilename() throws Exception {
        byte[] original = "original-image-payload".getBytes(StandardCharsets.UTF_8);
        stubResolver(original, "image/png", original.length);
        File temporaryDirectory = Files.createTempDirectory("nexa-compressed-upload").toFile();
        ImageCompressor compressor = new ImageCompressor(
                new SmallImageBackend(), temporaryDirectory);
        repository = new AttachmentRepository(attachmentApi, context, compressor);

        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> fileCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        ArgumentCaptor<RequestBody> hashCaptor = ArgumentCaptor.forClass(RequestBody.class);
        when(attachmentApi.upload(fileCaptor.capture(), isNull(), hashCaptor.capture()))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenAnswer(invocation -> {
            assertEquals(1, temporaryDirectory.listFiles().length);
            MultipartBody.Part file = fileCaptor.getValue();
            assertEquals("image/webp", file.body().contentType().toString());
            assertTrue(file.headers().get("Content-Disposition").contains("pic.webp"));
            Buffer encoded = new Buffer();
            file.body().writeTo(encoded);
            assertArrayEquals(new byte[] {8, 9, 10}, encoded.readByteArray());
            assertEquals("text/plain", hashCaptor.getValue().contentType().toString());
            Buffer hash = new Buffer();
            hashCaptor.getValue().writeTo(hash);
            assertEquals("000000", hash.readUtf8());
            return Response.success(new AttachmentDto("att-image", "pic.webp", "image/webp"));
        });

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        AttachmentUploadEvent.Uploaded uploaded =
                (AttachmentUploadEvent.Uploaded) events.get(events.size() - 1);
        assertEquals("000000", uploaded.getAttachment().getBlurHash());
        assertEquals(0, temporaryDirectory.listFiles().length);
    }

    @Test
    public void imageCompressionFailureUploadsOriginalWithoutBlurHash() throws Exception {
        byte[] original = "original-image-payload".getBytes(StandardCharsets.UTF_8);
        stubResolver(original, "image/jpeg", original.length);
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> fileCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        when(attachmentApi.upload(fileCaptor.capture(), isNull(), isNull())).thenReturn(uploadCall);
        AtomicReference<byte[]> sentBytes = new AtomicReference<>();
        when(uploadCall.execute()).thenAnswer(invocation -> {
            Buffer body = new Buffer();
            fileCaptor.getValue().body().writeTo(body);
            sentBytes.set(body.readByteArray());
            return Response.success(dto);
        });

        await(repository.upload(uri).test());

        assertArrayEquals(original, sentBytes.get());
        verify(attachmentApi).upload(any(MultipartBody.Part.class), isNull(), isNull());
    }

    @Test
    public void imageTempFileIsDeletedBeforeFailedUploadCompletes() throws Exception {
        byte[] original = "original-image-payload".getBytes(StandardCharsets.UTF_8);
        stubResolver(original, "image/png", original.length);
        File temporaryDirectory = Files.createTempDirectory("nexa-failed-upload").toFile();
        repository = new AttachmentRepository(
                attachmentApi, context,
                new ImageCompressor(new SmallImageBackend(), temporaryDirectory));
        Call<AttachmentDto> uploadCall = mock(Call.class);
        when(attachmentApi.upload(any(MultipartBody.Part.class), isNull(), any(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenThrow(new IOException("offline"));

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        assertTrue(singleFailure(events).getError() instanceof ApiError.Network);
        assertEquals(0, temporaryDirectory.listFiles().length);
    }

    @Test
    public void locationScrubFailureStopsImageUpload() throws Exception {
        byte[] original = "sensitive-image-payload".getBytes(StandardCharsets.UTF_8);
        stubResolver(original, "image/jpeg", original.length);
        repository = new AttachmentRepository(
                attachmentApi,
                context,
                new ImageCompressor(
                        new PrivacyFailingImageBackend(),
                        Files.createTempDirectory("nexa-privacy-failure").toFile()));

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        assertEquals(AttachmentRepository.ERROR_UNREADABLE,
                ((ApiError.Unknown) singleFailure(events).getError()).getCode());
        verify(attachmentApi, never()).upload(
                any(MultipartBody.Part.class), nullable(RequestBody.class), nullable(RequestBody.class));
    }

    @Test
    public void oversizeFileFailsTypedBeforeAnyRequest() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, "image/png",
                AttachmentRepository.MAX_UPLOAD_BYTES + 1);

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        AttachmentUploadEvent.Failed failed = singleFailure(events);
        assertEquals(AttachmentRepository.ERROR_TOO_LARGE,
                ((ApiError.Unknown) failed.getError()).getCode());
        verify(attachmentApi, never()).upload(
                any(MultipartBody.Part.class), nullable(RequestBody.class), nullable(RequestBody.class));
    }

    @Test
    public void streamThatOutgrowsCapMidReadAlsoFailsTyped() throws Exception {
        // statSize under-reports; the bounded read must still stop it.
        byte[] bytes = new byte[(int) AttachmentRepository.MAX_UPLOAD_BYTES + 1];
        stubResolver(bytes, "image/png", 100L);

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        assertTrue(events.get(events.size() - 1) instanceof AttachmentUploadEvent.Failed);
        assertEquals(AttachmentRepository.ERROR_TOO_LARGE,
                ((ApiError.Unknown) ((AttachmentUploadEvent.Failed)
                        events.get(events.size() - 1)).getError()).getCode());
    }

    @Test
    public void httpErrorMapsToApiError() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, "image/png", 4);
        Call<AttachmentDto> uploadCall = mock(Call.class);
        when(attachmentApi.upload(
                any(MultipartBody.Part.class), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenReturn(Response.error(
                413, ResponseBody.create(MediaType.parse("text/plain"), "")));

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        AttachmentUploadEvent.Failed failed = singleFailure(events);
        assertTrue(failed.getError() instanceof ApiError.Unknown);
    }

    @Test
    public void networkFailureMapsToApiErrorNetwork() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, "image/png", 4);
        Call<AttachmentDto> uploadCall = mock(Call.class);
        when(attachmentApi.upload(
                any(MultipartBody.Part.class), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenThrow(new IOException("down"));

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        assertTrue(singleFailure(events).getError() instanceof ApiError.Network);
    }

    @Test
    public void specificPickerHintBeatsGenericResolverType() throws Exception {
        // A provider that cannot sniff HEIC answers application/octet-stream;
        // the picker knew it was an image. The old `meta.mimeType ?: hint`
        // shipped that upload as a FILE.
        stubResolver(new byte[] {1, 2, 3, 4}, "application/octet-stream", 4);
        AtomicReference<String> sentType = new AtomicReference<>();
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> partCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        when(attachmentApi.upload(
                partCaptor.capture(), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenAnswer(invocation -> {
            sentType.set(partCaptor.getValue().body().contentType().toString());
            return Response.success(dto);
        });

        await(repository.upload(uri, "image/heic").test());

        assertEquals("image/heic", sentType.get());
    }

    @Test
    public void specificResolverTypeBeatsGenericHint() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, "video/mp4", 4);
        AtomicReference<String> sentType = new AtomicReference<>();
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> partCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        when(attachmentApi.upload(
                partCaptor.capture(), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenAnswer(invocation -> {
            sentType.set(partCaptor.getValue().body().contentType().toString());
            return Response.success(dto);
        });

        await(repository.upload(uri, "application/octet-stream").test());

        assertEquals("video/mp4", sentType.get());
    }

    @Test
    public void pickerWhitelistPinsTheServerAcceptedMimeList() {
        // Mirrors MagicBytes.ALLOWED_MIMES on the server plus the provider
        // aliases that sniff to an accepted type; drift surfaces here.
        assertArrayEquals(new String[] {
                "image/jpeg", "image/png", "image/webp", "image/gif",
                "video/mp4",
                "audio/mpeg", "audio/mp4", "audio/ogg",
                "application/pdf",
                "text/plain", "text/csv", "text/markdown",
                "application/zip",
                "application/msword",
                "application/vnd.ms-excel",
                "application/vnd.ms-powerpoint",
                "application/CDFV2",
                "application/x-ole-storage",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "audio/x-m4a",
                "video/quicktime",
                "application/octet-stream"
        }, AttachmentRepository.UPLOAD_ALLOWED_MIMES);
    }

    @Test
    public void noUsableTypeFallsBackToOctetStream() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, null, 4);
        AtomicReference<String> sentType = new AtomicReference<>();
        Call<AttachmentDto> uploadCall = mock(Call.class);
        ArgumentCaptor<MultipartBody.Part> partCaptor =
                ArgumentCaptor.forClass(MultipartBody.Part.class);
        when(attachmentApi.upload(
                partCaptor.capture(), nullable(RequestBody.class), nullable(RequestBody.class)))
                .thenReturn(uploadCall);
        when(uploadCall.execute()).thenAnswer(invocation -> {
            sentType.set(partCaptor.getValue().body().contentType().toString());
            return Response.success(dto);
        });

        await(repository.upload(uri, null).test());

        assertEquals("application/octet-stream", sentType.get());
    }

    @Test
    public void revokedUriPermissionFailsTypedInsteadOfEscapingTheStream() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, "image/png", 4);
        // The picker grant can be gone by upload time (activity recreated,
        // grant expired). An escaping SecurityException kills the caller's
        // ViewModel scope and takes the chat screen down with it.
        when(resolver.openInputStream(uri)).thenThrow(new SecurityException("PERMISSION_DENIED"));

        List<AttachmentUploadEvent> events = await(repository.upload(uri).test());

        AttachmentUploadEvent.Failed failed = singleFailure(events);
        assertEquals(AttachmentRepository.ERROR_UNREADABLE,
                ((ApiError.Unknown) failed.getError()).getCode());
        verify(attachmentApi, never()).upload(
                any(MultipartBody.Part.class), nullable(RequestBody.class), nullable(RequestBody.class));
    }

    @Test
    public void failedDownloadLeavesNoTruncatedFileInCache() throws Exception {
        File cacheDir = Files.createTempDirectory("nexa-attachments").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(contentCall);
        when(contentCall.execute()).thenReturn(Response.success(cutBody()));

        io.reactivex.rxjava3.observers.TestObserver<Result<File>> observer =
                repository.downloadToCache("att-1", "pic.png").test();
        observer.awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();
        Result<File> result = observer.values().get(0);

        assertTrue(result instanceof Result.Failure<?>);
        File[] files = new File(cacheDir, AttachmentRepository.CACHE_DIR_NAME).listFiles();
        assertTrue("truncated download left behind: "
                + (files == null ? List.of() : java.util.Arrays.asList(files)),
                files == null || files.length == 0);
    }

    @Test
    public void successfulDownloadStoresCiphertextAtRestAndReturnsDecryptedWorkingCopy()
            throws Exception {
        byte[] payload = "fake-png-bytes".getBytes(StandardCharsets.UTF_8);
        File cacheDir = Files.createTempDirectory("nexa-attachments").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(contentCall);
        when(contentCall.execute()).thenReturn(Response.success(
                ResponseBody.create(MediaType.parse("image/png"), payload)));

        Result<File> result = awaitDownload(repository.downloadToCache("att-1", "pic.png"));

        assertTrue(result instanceof Result.Success<?>);
        File working = (File) ((Result.Success<?>) result).getValue();
        // The returned file is the transient decrypted working copy…
        assertEquals(MediaCacheConfig.ATTACHMENTS_TRANSIENT_DIR_NAME, working.getParentFile().getName());
        assertArrayEquals(payload, Files.readAllBytes(working.toPath()));
        // …while the at-rest store holds only ciphertext (IV + body + GCM tag).
        File encrypted = new File(MediaCacheConfig.attachmentDirectory(cacheDir), working.getName());
        assertTrue(encrypted.isFile());
        byte[] stored = Files.readAllBytes(encrypted.toPath());
        assertEquals(EncryptedAttachmentStore.IV_LENGTH + payload.length + 16, stored.length);
        assertFalse(Arrays.equals(payload,
                Arrays.copyOfRange(stored, EncryptedAttachmentStore.IV_LENGTH, stored.length)));
    }

    @Test
    public void logoutDeletesDecryptedCopiesButPreservesEncryptedCache() throws Exception {
        byte[] payload = "first-account-attachment".getBytes(StandardCharsets.UTF_8);
        File cacheDir = Files.createTempDirectory("nexa-attachment-logout").toFile();
        AccountDataCleaner cleaner = attachmentAccountCleaner(cacheDir, new SessionOperationTracker());
        Call<ResponseBody> call = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(body(payload.length, payload)));

        Result<File> result = awaitDownload(repository.downloadToCache("att-1", "private.bin"));
        assertTrue(result instanceof Result.Success<?>);
        File working = (File) ((Result.Success<?>) result).getValue();
        File encrypted = new File(MediaCacheConfig.attachmentDirectory(cacheDir), working.getName());
        assertArrayEquals(payload, Files.readAllBytes(working.toPath()));
        byte[] ciphertext = Files.readAllBytes(encrypted.toPath());

        cleaner.clearForLogout(Completable.complete()).test()
                .awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();

        assertFalse("A decrypted copy survived sign-out", working.exists());
        assertArrayEquals(ciphertext, Files.readAllBytes(encrypted.toPath()));
    }

    @Test
    public void responseFromPreviousSessionCannotCreateADecryptedCopyAfterAccountSwitch()
            throws Exception {
        byte[] oldPayload = "first-account-attachment".getBytes(StandardCharsets.UTF_8);
        byte[] newPayload = "second-account-attachment".getBytes(StandardCharsets.UTF_8);
        File cacheDir = Files.createTempDirectory("nexa-attachment-switch").toFile();
        SessionOperationTracker tracker = new SessionOperationTracker();
        AccountDataCleaner cleaner = attachmentAccountCleaner(cacheDir, tracker);
        CountDownLatch oldCallStarted = new CountDownLatch(1);
        CountDownLatch releaseOldResponse = new CountDownLatch(1);
        CountDownLatch oldResponseReturned = new CountDownLatch(1);
        Call<ResponseBody> oldCall = mock(Call.class);
        when(attachmentApi.content("att-a")).thenReturn(oldCall);
        when(oldCall.execute()).thenAnswer(ignored -> {
            oldCallStarted.countDown();
            if (!releaseOldResponse.await(20, TimeUnit.SECONDS)) {
                throw new IOException("The delayed attachment fixture was not released");
            }
            Response<ResponseBody> response = Response.success(body(oldPayload.length, oldPayload));
            oldResponseReturned.countDown();
            return response;
        });
        Call<ResponseBody> newCall = mock(Call.class);
        when(attachmentApi.content("att-b")).thenReturn(newCall);
        when(newCall.execute()).thenReturn(Response.success(body(newPayload.length, newPayload)));

        var oldDownload = repository.downloadToCache("att-a", "private-a.bin").test();
        try {
            assertTrue("The old account did not enter the content request",
                    oldCallStarted.await(5, TimeUnit.SECONDS));
            cleaner.clearForLogout(Completable.complete()).test()
                    .awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();
            cleaner.startSession(Completable.complete(), Completable.complete()).test()
                    .awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();

            Result<File> current = awaitDownload(repository.downloadToCache("att-b", "private-b.bin"));
            assertTrue(current instanceof Result.Success<?>);
            File currentWorking = (File) ((Result.Success<?>) current).getValue();
            assertArrayEquals(newPayload, Files.readAllBytes(currentWorking.toPath()));
        } finally {
            releaseOldResponse.countDown();
        }

        oldDownload.awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();
        assertEquals("The mock must return a successful old HTTP response", 0L, oldResponseReturned.getCount());
        oldDownload.assertValue(result -> result instanceof Result.Failure<?>);
        File transientDir = MediaCacheConfig.transientAttachmentDirectory(cacheDir);
        assertFalse("The obsolete response created a decrypted copy in the new session",
                new File(transientDir, "att-a-private-a.bin").exists());
    }

    private AccountDataCleaner attachmentAccountCleaner(File cacheDir, SessionOperationTracker tracker) {
        when(context.getCacheDir()).thenReturn(cacheDir);
        when(context.getNoBackupFilesDir()).thenReturn(cacheDir);
        repository = new AttachmentRepository(attachmentApi, context, compressor,
                EncryptedAttachmentStore.withSecretKey(storeKey), tracker);
        AppDatabase database = mock(AppDatabase.class);
        OutboxDao outboxDao = mock(OutboxDao.class);
        when(database.outboxDao()).thenReturn(outboxDao);
        when(outboxDao.sealUnassignedLegacyOwners()).thenReturn(Completable.complete());
        OfflineOutboxScheduler scheduler = mock(OfflineOutboxScheduler.class);
        when(scheduler.cancelPending()).thenReturn(Completable.complete());
        E2eeSession e2ee = mock(E2eeSession.class);
        InboxReadWatermarkCache watermarks = mock(InboxReadWatermarkCache.class);
        return new AccountDataCleaner(database, scheduler, tracker, () -> repository, () -> e2ee, () -> watermarks);
    }

    @Test
    public void declaredOversizeDownloadFailsTypedWithoutWritingAnything() throws Exception {
        File cacheDir = Files.createTempDirectory("nexa-attachments").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(contentCall);
        when(contentCall.execute()).thenReturn(Response.success(
                body(AttachmentRepository.MAX_DOWNLOAD_BYTES + 1, new byte[] {1, 2, 3})));

        Result<File> result = awaitDownload(repository.downloadToCache("att-1", "big.bin"));

        assertTooLarge(result);
        File[] files = MediaCacheConfig.attachmentDirectory(cacheDir).listFiles();
        assertTrue(files == null || files.length == 0);
    }

    @Test
    public void streamThatOutgrowsTheDownloadCapMidTransferFailsTypedAndDeletesPartial()
            throws Exception {
        File cacheDir = Files.createTempDirectory("nexa-attachments").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(contentCall);
        // Content-Length lies low; the counted stream read is authoritative.
        when(contentCall.execute()).thenReturn(Response.success(
                body(-1L, endlessZeros(AttachmentRepository.MAX_DOWNLOAD_BYTES + 1))));

        Result<File> result = awaitDownload(repository.downloadToCache("att-1", "big.bin"));

        assertTooLarge(result);
        File[] files = MediaCacheConfig.attachmentDirectory(cacheDir).listFiles();
        assertTrue("partial file left behind: "
                + (files == null ? List.of() : java.util.Arrays.asList(files)),
                files == null || files.length == 0);
    }

    @Test
    public void networkFailureFallsBackToTheLocalEncryptedCopy() throws Exception {
        byte[] payload = "voice-note-bytes".getBytes(StandardCharsets.UTF_8);
        File cacheDir = Files.createTempDirectory("nexa-attachments").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(contentCall);
        when(contentCall.execute())
                .thenReturn(Response.success(ResponseBody.create(MediaType.parse("audio/mp4"), payload)))
                .thenThrow(new IOException("offline"));

        Result<File> first = awaitDownload(repository.downloadToCache("att-1", "note.m4a"));
        assertTrue(first instanceof Result.Success<?>);

        Result<File> offline = awaitDownload(repository.downloadToCache("att-1", "note.m4a"));
        assertTrue(offline instanceof Result.Success<?>);
        File working = (File) ((Result.Success<?>) offline).getValue();
        assertArrayEquals(payload, Files.readAllBytes(working.toPath()));
    }

    @Test
    public void networkFailureWithoutLocalCopySurfacesTheNetworkError() throws Exception {
        File cacheDir = Files.createTempDirectory("nexa-attachments").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-1")).thenReturn(contentCall);
        when(contentCall.execute()).thenThrow(new IOException("offline"));

        Result<File> result = awaitDownload(repository.downloadToCache("att-1", "note.m4a"));

        assertTrue(result instanceof Result.Failure<?>);
        assertTrue(((Result.Failure<?>) result).getError() instanceof ApiError.Network);
    }

    @Test
    public void cacheFirstDownloadSkipsSecondNetworkFetchWhenEncryptedCacheExists() throws Exception {
        byte[] payload = "cached-audio-bytes".getBytes(StandardCharsets.UTF_8);
        File cacheDir = Files.createTempDirectory("nexa-cache-first").toFile();
        when(context.getCacheDir()).thenReturn(cacheDir);
        Call<ResponseBody> contentCall = mock(Call.class);
        when(attachmentApi.content("att-cache")).thenReturn(contentCall);
        when(contentCall.execute())
                .thenReturn(Response.success(ResponseBody.create(MediaType.parse("audio/mp4"), payload)));

        Result<File> first = awaitDownload(repository.downloadToCache("att-cache", "note.m4a"));
        assertTrue(first instanceof Result.Success<?>);

        Result<File> second = awaitDownload(repository.downloadToCache("att-cache", "note.m4a"));
        assertTrue(second instanceof Result.Success<?>);
        File working = (File) ((Result.Success<?>) second).getValue();
        assertArrayEquals(payload, Files.readAllBytes(working.toPath()));
        verify(attachmentApi, org.mockito.Mockito.times(1)).content("att-cache");
    }

    private static Result<File> awaitDownload(
            io.reactivex.rxjava3.core.Single<Result<File>> single) {
        io.reactivex.rxjava3.observers.TestObserver<Result<File>> observer = single.test();
        observer.awaitDone(30, TimeUnit.SECONDS).assertComplete().assertNoErrors();
        return observer.values().get(0);
    }

    private static void assertTooLarge(Result<File> result) {
        assertTrue(result instanceof Result.Failure<?>);
        ApiError error = ((Result.Failure<?>) result).getError();
        assertTrue(error instanceof ApiError.Unknown);
        assertEquals(AttachmentRepository.ERROR_TOO_LARGE, ((ApiError.Unknown) error).getCode());
    }

    private static ResponseBody body(long contentLength, byte[] bytes) {
        return body(contentLength, new ByteArrayInputStream(bytes));
    }

    private static ResponseBody body(long contentLength, InputStream stream) {
        return new ResponseBody() {
            @Override
            public MediaType contentType() {
                return MediaType.parse("application/octet-stream");
            }

            @Override
            public long contentLength() {
                return contentLength;
            }

            @Override
            public BufferedSource source() {
                return Okio.buffer(Okio.source(stream));
            }
        };
    }

    private static InputStream endlessZeros(long total) {
        return new InputStream() {
            private long remaining = total;

            @Override
            public int read(byte[] buffer, int offset, int length) {
                if (remaining <= 0L) {
                    return -1;
                }
                int count = (int) Math.min(length, remaining);
                Arrays.fill(buffer, offset, offset + count, (byte) 0);
                remaining -= count;
                return count;
            }

            @Override
            public int read() {
                if (remaining <= 0L) {
                    return -1;
                }
                remaining--;
                return 0;
            }
        };
    }

    @Test
    public void readBoundedClosesResolverStream() throws Exception {
        stubResolver(new byte[] {1, 2, 3, 4}, "image/png", 4);
        AtomicBoolean closed = new AtomicBoolean();
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[] {1, 2, 3, 4}) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        });

        repository.readBounded(uri, 4);

        assertTrue("picker stream must be closed after reading", closed.get());
    }

    private void stubResolver(byte[] bytes, String mime, long size) throws Exception {
        when(context.getContentResolver()).thenReturn(resolver);
        when(resolver.query(uri, null, null, null, null)).thenReturn(null);
        if (size >= 0L) {
            ParcelFileDescriptor descriptor = mock(ParcelFileDescriptor.class);
            when(descriptor.getStatSize()).thenReturn(size);
            doNothing().when(descriptor).close();
            when(resolver.openFileDescriptor(uri, "r")).thenReturn(descriptor);
        } else {
            when(resolver.openFileDescriptor(uri, "r")).thenReturn(null);
        }
        when(resolver.getType(uri)).thenReturn(mime);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(bytes));
        when(uri.getLastPathSegment()).thenReturn("pic.png");
    }

    private static List<AttachmentUploadEvent> await(
            TestSubscriber<AttachmentUploadEvent> observer) {
        observer.awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();
        return observer.values();
    }

    private static AttachmentUploadEvent.Failed singleFailure(
            List<AttachmentUploadEvent> events) {
        AttachmentUploadEvent.Failed failure = null;
        int failures = 0;
        for (AttachmentUploadEvent event : events) {
            if (event instanceof AttachmentUploadEvent.Failed failed) {
                failure = failed;
                failures++;
            }
        }
        assertEquals(1, failures);
        return failure;
    }

    /** 2xx body whose stream dies mid-transfer. */
    private static ResponseBody cutBody() {
        return new ResponseBody() {
            @Override
            public MediaType contentType() {
                return MediaType.parse("application/octet-stream");
            }

            @Override
            public long contentLength() {
                return -1L;
            }

            @Override
            public BufferedSource source() {
                Source source = new Source() {
                    @Override
                    public long read(Buffer sink, long byteCount) throws IOException {
                        throw new IOException("cut");
                    }

                    @Override
                    public Timeout timeout() {
                        return Timeout.NONE;
                    }

                    @Override
                    public void close() {
                    }
                };
                return Okio.buffer(source);
            }
        };
    }

    private static class FailingImageBackend implements ImageCompressor.Backend {
        @Override
        public ImageCompressor.Dimensions readDimensions(byte[] source) throws IOException {
            throw new IOException("test decode failure");
        }

        @Override public int readOrientation(byte[] source, String mimeType) { return 1; }
        @Override public ImageCompressor.Raster decode(byte[] source, int sampleSize) { return null; }
        @Override public ImageCompressor.Raster orientAndScale(
                ImageCompressor.Raster source, int orientation, int maximumLongEdge) {
            return null;
        }
        @Override public String encodeBlurHash(
                ImageCompressor.Raster raster, int maximumEdge, int componentsX, int componentsY) {
            return null;
        }
        @Override public int apiLevel() { return 30; }
        @Override public byte[] encode(
                ImageCompressor.Raster raster, ImageCompressor.Encoding encoding) {
            return null;
        }
        @Override public byte[] stripLocationMetadata(byte[] source, String mimeType)
                throws IOException {
            return source;
        }
        @Override public void recycle(ImageCompressor.Raster raster) { }
    }

    private static final class PrivacyFailingImageBackend extends FailingImageBackend {
        @Override
        public byte[] stripLocationMetadata(byte[] source, String mimeType) throws IOException {
            throw new IOException("controlled metadata cleanup failure");
        }
    }

    private static final class SmallImageBackend implements ImageCompressor.Backend {
        private final FakeRaster raster = new FakeRaster(2, 2, false);

        @Override public ImageCompressor.Dimensions readDimensions(byte[] source) {
            return new ImageCompressor.Dimensions(2, 2);
        }
        @Override public int readOrientation(byte[] source, String mimeType) { return 1; }
        @Override public ImageCompressor.Raster decode(byte[] source, int sampleSize) {
            return raster;
        }
        @Override public ImageCompressor.Raster orientAndScale(
                ImageCompressor.Raster source, int orientation, int maximumLongEdge) {
            return source;
        }
        @Override public String encodeBlurHash(
                ImageCompressor.Raster source, int maximumEdge, int componentsX, int componentsY) {
            return "000000";
        }
        @Override public int apiLevel() { return 30; }
        @Override public byte[] encode(
                ImageCompressor.Raster source, ImageCompressor.Encoding encoding) {
            assertEquals(ImageCompressor.Encoding.WEBP_LOSSY, encoding);
            return new byte[] {8, 9, 10};
        }
        @Override public byte[] stripLocationMetadata(byte[] source, String mimeType) {
            return source;
        }
        @Override public void recycle(ImageCompressor.Raster source) { }
    }

    private static final class FakeRaster implements ImageCompressor.Raster {
        private final int width;
        private final int height;
        private final boolean alpha;

        private FakeRaster(int width, int height, boolean alpha) {
            this.width = width;
            this.height = height;
            this.alpha = alpha;
        }

        @Override public int width() { return width; }
        @Override public int height() { return height; }
        @Override public boolean hasAlpha() { return alpha; }
    }

    @Test
    public void copyAttachmentForForwardCallsCopyEndpoint() throws Exception {
        AttachmentDto copied = new AttachmentDto("att-copy", "clip.mp4", "video/mp4", 128L);
        @SuppressWarnings("unchecked")
        Call<AttachmentDto> call = mock(Call.class);
        when(call.execute()).thenReturn(Response.success(201, copied));
        when(attachmentApi.copyAttachment("att-src")).thenReturn(call);

        Result<AttachmentDto> result = repository.copyAttachmentForForward("att-src").blockingGet();
        assertTrue(result instanceof Result.Success<?>);
        assertEquals("att-copy", ((Result.Success<AttachmentDto>) result).getValue().getId());
    }

    @Test
    public void uploadVideoUsesVideoCompressorAndPresignedDirectPutWithProgress() throws Exception {
        byte[] video = UploadVideoFixture.original();
        File cacheDir = Files.createTempDirectory("nexa-att-presign").toFile();
        VideoCompressor videoCompressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(@NonNull Uri sourceUri) {
                return new VideoCompressor.VideoProbe(720, 1280, video.length, "video/mp4", 3_000L);
            }

            @Override
            public void transcode(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    @androidx.annotation.Nullable VideoCompressor.ProgressCallback onProgress) {
            }

            @Override
            public void copyStream(
                    @NonNull Uri sourceUri,
                    @NonNull File destinationFile,
                    long maxBytes,
                    @androidx.annotation.Nullable VideoCompressor.ProgressCallback onProgress) throws IOException {
                Files.write(destinationFile.toPath(), video);
            }
        }, cacheDir);

        try (MockWebServer s3Mock = new MockWebServer()) {
            s3Mock.enqueue(new MockResponse().setResponseCode(200));
            s3Mock.start();

            PresignDirectUploader uploader = new PresignDirectUploader(new OkHttpClient());
            AttachmentRepository presignRepo = new AttachmentRepository(
                    attachmentApi, context, compressor,
                    EncryptedAttachmentStore.withSecretKey(storeKey),
                    new SessionOperationTracker(), videoCompressor, uploader);

            stubResolver(video, "video/mp4", (long) video.length);
            when(uri.getLastPathSegment()).thenReturn("clip.mp4");

            PresignUploadResponse presignResp = new PresignUploadResponse(
                    true,
                    "up-1",
                    s3Mock.url("/bucket/attachments/clip.mp4").toString(),
                    "PUT",
                    java.util.Map.of("Content-Type", "video/mp4"),
                    "tok-1",
                    "2026-12-10T18:00:00Z");
            @SuppressWarnings("unchecked")
            Call<PresignUploadResponse> presignCall = mock(Call.class);
            when(presignCall.execute()).thenReturn(Response.success(presignResp));
            when(attachmentApi.presign(any(PresignUploadRequest.class))).thenReturn(presignCall);

            AttachmentDto finalized = new AttachmentDto("att-vid-1", "clip.mp4", "video/mp4", (long) video.length);
            @SuppressWarnings("unchecked")
            Call<AttachmentDto> finalizeCall = mock(Call.class);
            when(finalizeCall.execute()).thenReturn(Response.success(finalized));
            when(attachmentApi.finalizeUpload(eq("up-1"), any(FinalizeUploadRequest.class)))
                    .thenReturn(finalizeCall);

            TestSubscriber<AttachmentUploadEvent> subscriber = presignRepo.upload(uri).test();
            List<AttachmentUploadEvent> events = await(subscriber);
            RecordedRequest putReq = s3Mock.takeRequest(2, TimeUnit.SECONDS);
            assertNotNull(putReq);
            assertEquals("PUT", putReq.getMethod());
            org.junit.Assert.assertArrayEquals(UploadVideoFixture.sanitized(), putReq.getBody().readByteArray());
            assertNull(putReq.getHeader("Authorization"));
            assertTrue(events.stream().anyMatch(e -> e instanceof AttachmentUploadEvent.Uploaded u
                    && "att-vid-1".equals(u.getAttachment().getId())));
            assertTrue(events.stream().anyMatch(e -> e instanceof AttachmentUploadEvent.Progress p
                    && p.getFraction() > 0f));
        }
    }

    @Test
    public void describeInfersVideoAndImageMimeWhenContentResolverReturnsNull() throws Exception {
        stubResolver("mp4-bytes".getBytes(StandardCharsets.UTF_8), null, 9L);
        when(uri.getLastPathSegment()).thenReturn("clip-123.mp4");
        when(uri.toString()).thenReturn("file:///data/user/0/com.nexachat/cache/camera-capture/clip-123.mp4");

        LocalAttachment videoMeta = repository.describe(uri).blockingGet();
        assertEquals("video/mp4", videoMeta.getMimeType());
        assertEquals(com.nexachat.core.network.dto.MessageDto.TYPE_VIDEO, videoMeta.getType());

        assertEquals("image/jpeg",
                AttachmentDto.inferMimeFromNameOrUri(null, "file:///tmp/PHOTO.JPG?x=1"));
    }
}
