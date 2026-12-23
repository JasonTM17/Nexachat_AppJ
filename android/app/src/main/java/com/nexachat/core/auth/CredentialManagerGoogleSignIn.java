package com.nexachat.core.auth;

import android.content.Context;
import android.os.Bundle;
import android.os.CancellationSignal;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException;
import androidx.credentials.exceptions.GetCredentialUnsupportedException;
import androidx.credentials.exceptions.NoCredentialException;

import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import com.nexachat.BuildConfig;

import javax.inject.Inject;
import javax.inject.Singleton;

import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Single;

/**
 * Credential Manager implementation of {@link GoogleSignInClient}.
 *
 * <p>The requested option deliberately disables the "authorized accounts" filter:
 * linking is offered to accounts that never signed in to this app, and the
 * server-side check (password + nonce + sub) is what grants the session.
 * The nonce binds the returned token to one server-issued value.
 */
@Singleton
public final class CredentialManagerGoogleSignIn implements GoogleSignInClient {

    private final Context appContext;

    @Inject
    public CredentialManagerGoogleSignIn(@ApplicationContext Context appContext) {
        this.appContext = appContext;
    }

    @Override
    public boolean isConfigured() {
        return !BuildConfig.GOOGLE_WEB_CLIENT_ID.isEmpty();
    }

    @Override
    public Single<String> idToken(Context activityContext, String nonce) {
        return idToken(activityContext, nonce, new CancellationSignal());
    }

    @Override
    public Single<String> idToken(
            Context activityContext,
            String nonce,
            @Nullable CancellationSignal callerSignal) {
        return Single.create(emitter -> {
            if (!isConfigured()) {
                emitter.tryOnError(new GoogleSignInException(
                        GoogleSignInException.Reason.UNAVAILABLE));
                return;
            }
            CancellationSignal cancellationSignal = callerSignal != null
                    ? callerSignal
                    : new CancellationSignal();
            emitter.setCancellable(cancellationSignal::cancel);
            GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                    .setServerClientId(BuildConfig.GOOGLE_WEB_CLIENT_ID)
                    .setNonce(nonce)
                    .setFilterByAuthorizedAccounts(false)
                    .setAutoSelectEnabled(false)
                    .build();
            GetCredentialRequest request = new GetCredentialRequest.Builder()
                    .addCredentialOption(option)
                    .build();
            CredentialManager manager = CredentialManager.create(appContext);
            manager.getCredentialAsync(
                    activityContext,
                    request,
                    cancellationSignal,
                    ContextCompat.getMainExecutor(appContext),
                    new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                        @Override
                        public void onResult(GetCredentialResponse response) {
                            if (emitter.isDisposed()) {
                                return;
                            }
                            try {
                                emitter.onSuccess(extractIdToken(response));
                            } catch (GoogleSignInException failure) {
                                emitter.tryOnError(failure);
                            }
                        }

                        @Override
                        public void onError(GetCredentialException error) {
                            if (!emitter.isDisposed()) {
                                emitter.tryOnError(map(error));
                            }
                        }
                    });
        });
    }

    private static String extractIdToken(GetCredentialResponse response)
            throws GoogleSignInException {
        Credential credential = response.getCredential();
        if (!(credential instanceof CustomCredential custom)
                || !GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(
                        custom.getType())) {
            throw new GoogleSignInException(GoogleSignInException.Reason.FAILED);
        }
        Bundle data = custom.getData();
        try {
            GoogleIdTokenCredential googleCredential = GoogleIdTokenCredential.createFrom(data);
            String token = googleCredential.getIdToken();
            if (token == null || token.isBlank()) {
                throw new GoogleSignInException(GoogleSignInException.Reason.FAILED);
            }
            return token;
        } catch (RuntimeException exception) {
            // The googleid AAR does not declare its parsing failure in the JVM
            // signature; treat any parse failure as a local failure.
            throw new GoogleSignInException(GoogleSignInException.Reason.FAILED, exception);
        }
    }

    // getType() is library-group restricted, yet the provider's type string is
    // the only carrier of the NETWORK signal — Play services reports provider
    // failures as GetCredentialCustomException with vendor type strings and no
    // dedicated network exception class exists in androidx.credentials.
    @android.annotation.SuppressLint("RestrictedApi")
    static GoogleSignInException map(@NonNull GetCredentialException error) {
        if (error instanceof GetCredentialCancellationException) {
            return new GoogleSignInException(GoogleSignInException.Reason.CANCELLED, error);
        }
        if (error instanceof NoCredentialException) {
            return new GoogleSignInException(GoogleSignInException.Reason.NO_ACCOUNT, error);
        }
        if (error instanceof GetCredentialProviderConfigurationException) {
            return new GoogleSignInException(GoogleSignInException.Reason.DEVELOPER_ERROR, error);
        }
        if (error instanceof GetCredentialUnsupportedException) {
            return new GoogleSignInException(GoogleSignInException.Reason.UNAVAILABLE, error);
        }
        // Providers have no dedicated network exception type; a NETWORK marker
        // in the provider's type string is the only honest signal to retry on.
        String type = error.getType();
        if (type != null
                && type.toUpperCase(java.util.Locale.ROOT).contains("NETWORK")) {
            return new GoogleSignInException(GoogleSignInException.Reason.NETWORK, error);
        }
        return new GoogleSignInException(GoogleSignInException.Reason.FAILED, error);
    }
}
