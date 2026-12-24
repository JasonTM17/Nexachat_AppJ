package com.nexachat.feature.contacts.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import android.os.Bundle;
import androidx.fragment.app.FragmentManager;
import com.nexachat.core.storage.TokenStore;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
public final class UserSearchFragmentTest {
    @After
    public void resetSchedulers() {
        RxAndroidPlugins.reset();
        RxJavaPlugins.reset();
    }

    @Test
    public void rotationBeforeRefreshCheckPreservesLinkUntilSheetShownOnce() throws Exception {
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        String id = "11111111-2222-3333-4444-555555555555";
        AtomicReference<String> pending = new AtomicReference<>(id);
        Bundle args = mock(Bundle.class);
        when(args.getString("qrUserId")).thenAnswer(ignored -> pending.get());
        doAnswer(ignored -> pending.getAndSet(null)).when(args).remove("qrUserId");
        PublishProcessor<Boolean> session = PublishProcessor.create();
        SerialDisposable firstCheck = new SerialDisposable();
        UserSearchFragment original = fragment(args, session, firstCheck);
        original.onResume();
        assertTrue(session.hasSubscribers());
        firstCheck.set(null);
        assertFalse(session.hasSubscribers());

        UserSearchFragment replacement = fragment(args, session, new SerialDisposable());
        FragmentManager children = mock(FragmentManager.class);
        when(replacement.getChildFragmentManager()).thenReturn(children);
        try (var sheets = mockStatic(QrFriendSheetFragment.class)) {
            QrFriendSheetFragment sheet = mock(QrFriendSheetFragment.class);
            sheets.when(() -> QrFriendSheetFragment.forScannedUser(id)).thenReturn(sheet);
            replacement.onResume();
            session.onNext(true);
            replacement.onResume();
            assertFalse(session.hasSubscribers());
            org.mockito.Mockito.verify(sheet).show(children, QrFriendSheetFragment.TAG);
        }
    }

    private static UserSearchFragment fragment(Bundle args, PublishProcessor<Boolean> session,
                                               SerialDisposable check) throws Exception {
        UserSearchFragment fragment = mock(UserSearchFragment.class);
        doCallRealMethod().when(fragment).onResume();
        when(fragment.getArguments()).thenReturn(args);
        when(fragment.isAdded()).thenReturn(true);
        when(fragment.isResumed()).thenReturn(true);
        fragment.tokenStore = mock(TokenStore.class);
        when(fragment.tokenStore.getHasValidRefresh()).thenReturn(session);
        Field field = UserSearchFragment.class.getDeclaredField("qrSessionDisposable");
        field.setAccessible(true);
        field.set(fragment, check);
        return fragment;
    }
}
