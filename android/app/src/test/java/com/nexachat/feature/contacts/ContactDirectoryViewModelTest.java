package com.nexachat.feature.contacts;


import com.nexachat.feature.contacts.viewmodel.ContactDirectoryViewModel;
import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.ContactDirectory;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import java.util.Optional;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

public final class ContactDirectoryViewModelTest {

    @Rule public final InstantTaskExecutorRule taskExecutorRule = new InstantTaskExecutorRule();

    @Before public void setUp() {
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
    }

    @After public void tearDown() {
        RxAndroidPlugins.reset();
        RxJavaPlugins.reset();
    }

    private static Contact contact(String id, String name, String alias) {
        return new Contact(id, null, name, alias, null, null);
    }

    @Test public void coldCacheTriggersOneContactsLoadAndPublishesLaterAliasUpdates() {
        ContactsRepository repository = mock(ContactsRepository.class);
        BehaviorProcessor<Optional<List<Contact>>> flow =
                BehaviorProcessor.createDefault(Optional.empty());
        when(repository.currentContacts()).thenReturn(Optional.empty());
        when(repository.getContactsFlow()).thenReturn(flow);
        when(repository.contacts()).thenReturn(Single.just(new Result.Success<>(List.of())));

        ContactDirectoryViewModel viewModel = new ContactDirectoryViewModel(repository);

        verify(repository).contacts();
        assertEquals(ContactDirectory.empty(), viewModel.getDirectory().getValue());

        List<Contact> contacts = List.of(contact("u-1", "Ngọc An", "Bé Na"));
        flow.onNext(Optional.of(contacts));
        assertEquals(ContactDirectory.from(contacts), viewModel.getDirectory().getValue());
        assertEquals("Bé Na", viewModel.getDirectory().getValue().labelFor("u-1", "Ngọc An"));
    }

    @Test public void warmCachePublishesImmediatelyWithoutNetworkRefresh() {
        ContactsRepository repository = mock(ContactsRepository.class);
        List<Contact> contacts = List.of(contact("u-1", "Ngọc An", "Bé Na"));
        when(repository.currentContacts()).thenReturn(Optional.of(contacts));
        when(repository.getContactsFlow()).thenReturn(
                BehaviorProcessor.createDefault(Optional.of(contacts)));

        ContactDirectoryViewModel viewModel = new ContactDirectoryViewModel(repository);

        verify(repository, never()).contacts();
        assertEquals("Bé Na", viewModel.getDirectory().getValue().aliasOf("u-1"));
    }
}
