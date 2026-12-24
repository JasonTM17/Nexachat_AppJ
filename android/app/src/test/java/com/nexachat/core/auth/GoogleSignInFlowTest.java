package com.nexachat.core.auth;

import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.network.dto.AuthResponse;
import com.nexachat.core.network.dto.GoogleNonceResponse;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.repository.AuthRepository;
import com.nexachat.data.model.AuthSessionResult;
import org.junit.Test;
import io.reactivex.rxjava3.core.Single;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
/**
 * The nonce -> Credential Manager -> server chain, including every short
 * circuit, without Android classes: the fake client ignores the context.
 */
public final class GoogleSignInFlowTest {

    private final AuthRepository repository = mock(AuthRepository.class);
    private final AuthResponse session = new AuthResponse(
            new UserDto("u-1", "+84912345678", "Minh", null), "access", 900, "refresh");

    @Test
    public void signInExchangesTheNonceAndToken() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        when(repository.googleSignIn("id-token", "nonce-1")).thenReturn(
                Single.just(new Result.Success<>(AuthSessionResult.existing(session))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals("nonce-1", client.lastNonce);
        assertEquals(1, client.calls);
        verify(repository).googleSignIn("id-token", "nonce-1");
    }

    @Test
    public void signInIsUnavailableWithoutACompiledClientId() {
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(false, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(GoogleSignInFlow.CODE_UNAVAILABLE,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
        verify(repository, never()).requestGoogleNonce();
        assertEquals(0, client.calls);
    }

    @Test
    public void aFailedNonceRequestStopsBeforeCredentialManager() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(Result.failure(new ApiError.Network("offline"))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertTrue(((Result.Failure<?>) result).getError() instanceof ApiError.Network);
        assertEquals(0, client.calls);
        verify(repository, never()).googleSignIn(anyString(), anyString());
    }

    @Test
    public void anEmptyNonceIsRejectedBeforeCredentialManager() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("", 300))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(0, client.calls);
    }

    @Test
    public void cancellationIsReportedWithItsOwnCode() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true,
                new GoogleSignInException(GoogleSignInException.Reason.CANCELLED));
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertEquals(GoogleSignInFlow.CODE_CANCELLED,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
        verify(repository, never()).googleSignIn(anyString(), anyString());
    }

    @Test
    public void noAccountIsReportedWithItsOwnCode() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true,
                new GoogleSignInException(GoogleSignInException.Reason.NO_ACCOUNT));
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertEquals(GoogleSignInFlow.CODE_NO_ACCOUNT,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
    }

    @Test
    public void aDeveloperErrorIsReportedWithItsOwnCode() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true,
                new GoogleSignInException(GoogleSignInException.Reason.DEVELOPER_ERROR));
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertEquals(GoogleSignInFlow.CODE_DEVELOPER_ERROR,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
    }

    @Test
    public void aProviderNetworkFailureReportsNetwork() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true,
                new GoogleSignInException(GoogleSignInException.Reason.NETWORK));
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(((Result.Failure<?>) result).getError() instanceof ApiError.Network);
    }

    @Test
    public void aDisabledServerFeatureOnTheNonceIsReportedAsNotAvailable() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(Result.failure(new ApiError.Unknown("NOT_FOUND", 404))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertEquals(GoogleSignInFlow.CODE_NOT_AVAILABLE,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
        assertEquals(0, client.calls);
        verify(repository, never()).googleSignIn(anyString(), anyString());
    }

    @Test
    public void aDisabledServerFeatureOnSignInIsReportedAsNotAvailable() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        when(repository.googleSignIn("id-token", "nonce-1")).thenReturn(
                Single.just(Result.failure(new ApiError.Unknown("NOT_FOUND", 404))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertEquals(GoogleSignInFlow.CODE_NOT_AVAILABLE,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
    }

    @Test
    public void anUnlinkedAccount404KeepsItsServerCode() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))));
        when(repository.googleSignIn("id-token", "nonce-1")).thenReturn(
                Single.just(Result.failure(
                        new ApiError.Unknown("GOOGLE_ACCOUNT_NOT_LINKED", 404))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertEquals("GOOGLE_ACCOUNT_NOT_LINKED",
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
    }

    @Test
    public void aDisabledServerFeatureOnTheLinkNonceIsReportedAsNotAvailable() {
        when(repository.requestGoogleLinkNonce()).thenReturn(
                Single.just(Result.failure(new ApiError.Unknown("NOT_FOUND", 404))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<Unit> result = flow.link(null, "secret123").blockingGet();

        assertEquals(GoogleSignInFlow.CODE_NOT_AVAILABLE,
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
        assertEquals(0, client.calls);
    }

    @Test
    public void linkSendsTokenNonceAndPassword() {
        when(repository.requestGoogleLinkNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-2", 300))));
        when(repository.linkGoogle("id-token", "nonce-2", "secret123")).thenReturn(
                Single.just(new Result.Success<>(Unit.INSTANCE)));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<Unit> result = flow.link(null, "secret123").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        verify(repository).linkGoogle(eq("id-token"), eq("nonce-2"), eq("secret123"));
        verify(repository, never()).requestGoogleNonce();
    }

    @Test
    public void aPrefetchedNonceIsConsumedByTheNextSignIn() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))),
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-2", 300))));
        when(repository.googleSignIn("id-token", "nonce-1")).thenReturn(
                Single.just(new Result.Success<>(AuthSessionResult.existing(session))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        flow.prefetchSignInNonce();
        verify(repository).requestGoogleNonce(); // the request ran before the tap

        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        assertEquals("nonce-1", client.lastNonce);
        verify(repository).googleSignIn("id-token", "nonce-1");
    }

    @Test
    public void eachAttemptConsumesItsOwnNonceAndNeverReplaysOne() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))),
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-2", 300))),
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-3", 300))));
        when(repository.googleSignIn(anyString(), anyString())).thenReturn(
                Single.just(new Result.Success<>(AuthSessionResult.existing(session))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        flow.prefetchSignInNonce();
        flow.signIn(null).ignoreElement().blockingAwait();
        assertEquals("nonce-1", client.lastNonce);

        flow.signIn(null).ignoreElement().blockingAwait();

        assertEquals("nonce-2", client.lastNonce);
        verify(repository).googleSignIn("id-token", "nonce-2");
    }

    @Test
    public void aNonceNearExpiryIsDiscardedAndReissued() {
        java.util.concurrent.atomic.AtomicLong clock =
                new java.util.concurrent.atomic.AtomicLong(1_000_000L);
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-1", 300))),
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-2", 300))),
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-3", 300))));
        when(repository.googleSignIn(anyString(), anyString())).thenReturn(
                Single.just(new Result.Success<>(AuthSessionResult.existing(session))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client, clock::get);

        flow.prefetchSignInNonce();
        // 190 s idle on the login screen leaves 110 s of a 300 s TTL: not
        // enough for the sheet plus the exchange round trip.
        clock.addAndGet(190_000L);
        flow.signIn(null).ignoreElement().blockingAwait();

        verify(repository).googleSignIn("id-token", "nonce-3");
    }

    @Test
    public void aPrefetchFailureSurfacesAtTheTap() {
        when(repository.requestGoogleNonce()).thenReturn(
                Single.just(Result.failure(new ApiError.Network("offline"))),
                Single.just(Result.failure(new ApiError.Network("offline"))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        flow.prefetchSignInNonce();
        Result<AuthSessionResult> result = flow.signIn(null).blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertTrue(((Result.Failure<?>) result).getError() instanceof ApiError.Network);
        assertEquals(0, client.calls);
        verify(repository, never()).googleSignIn(anyString(), anyString());
    }

    @Test
    public void prefetchIsANoOpWithoutConfiguration() {
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(false, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        flow.prefetchSignInNonce();

        verify(repository, never()).requestGoogleNonce();
    }

    @Test
    public void linkSurfacesTheServerError() {
        when(repository.requestGoogleLinkNonce()).thenReturn(
                Single.just(new Result.Success<>(new GoogleNonceResponse("nonce-3", 300))));
        when(repository.linkGoogle(anyString(), anyString(), anyString())).thenReturn(
                Single.just(Result.failure(new ApiError.Unknown("GOOGLE_ACCOUNT_ALREADY_LINKED"))));
        FakeGoogleSignInClient client = new FakeGoogleSignInClient(true, "id-token");
        GoogleSignInFlow flow = new GoogleSignInFlow(repository, client);

        Result<Unit> result = flow.link(null, "secret123").blockingGet();

        assertEquals("GOOGLE_ACCOUNT_ALREADY_LINKED",
                ((ApiError.Unknown) ((Result.Failure<?>) result).getError()).getCode());
    }
}
