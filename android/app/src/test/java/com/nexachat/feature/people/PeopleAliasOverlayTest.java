package com.nexachat.feature.people;


import com.nexachat.feature.people.viewmodel.PeopleViewModel;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.Contact;
import com.nexachat.feature.people.model.PeopleTab;
import com.nexachat.feature.people.repository.FriendsRepository;
import com.nexachat.feature.people.repository.FriendsRepository.Overview;
import com.nexachat.feature.people.repository.FriendsRepository.Person;
import com.nexachat.feature.people.viewmodel.PeopleViewModel.UiState;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import java.util.Optional;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

public final class PeopleAliasOverlayTest {

    @Rule public final InstantTaskExecutorRule taskExecutorRule = new InstantTaskExecutorRule();

    private FriendsRepository friends;
    private ContactsRepository contacts;
    private BehaviorProcessor<Optional<List<Contact>>> contactsFlow;

    @Before public void setUp() {
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setIoSchedulerHandler(
                scheduler -> Schedulers.trampoline());
        friends = mock(FriendsRepository.class);
        contacts = mock(ContactsRepository.class);
        contactsFlow = BehaviorProcessor.createDefault(Optional.empty());
        when(contacts.getContactsFlow()).thenReturn(contactsFlow);
        when(contacts.contacts()).thenReturn(Single.just(new Result.Success<>(List.of())));
        when(contacts.openDirectConversation(anyString(), eq(null)))
                .thenReturn(Single.just(new Result.Success<>("conv-1")));
        Person lan = new Person("lan", "Lan", null);
        Person binh = new Person("binh", "Bình", null);
        when(friends.overview()).thenReturn(Single.just(new Result.Success<>(
                new Overview(List.of(lan), List.of(), List.of(), List.of(binh)))));
    }

    @After public void tearDown() {
        io.reactivex.rxjava3.plugins.RxJavaPlugins.reset();
    }

    private static Contact contact(String id, String name, String alias) {
        return new Contact(id, null, name, alias, null, null);
    }

    @Test public void savedAliasOverlaysFriendsRowsAndSearchMatchesAliasAndRealName() {
        PeopleViewModel vm = new PeopleViewModel(new SavedStateHandle(), friends, contacts, "me");
        vm.start(PeopleTab.FRIENDS, null);
        assertEquals(new Person("binh", "Bình", null), vm.getUiState().getValue().getFriends().get(0));

        contactsFlow.onNext(Optional.of(List.of(contact("binh", "Bình", "Bé Bông"))));
        UiState aliased = vm.getUiState().getValue();
        Person row = aliased.getFriends().get(0);
        assertEquals("Bé Bông", row.label());
        assertEquals("Bình", row.displayName());
        assertEquals(aliased.getFriends(), List.of(new Person("binh", "Bình", null, "Bé Bông")));

        vm.setQuery("be bong");
        assertEquals(List.of(row), vm.getUiState().getValue().visiblePeople());
        vm.setQuery("binh");
        assertEquals(List.of(row), vm.getUiState().getValue().visiblePeople());

        contactsFlow.onNext(Optional.of(List.of(contact("binh", "Bình", null))));
        UiState cleared = vm.getUiState().getValue();
        assertEquals(new Person("binh", "Bình", null), cleared.getFriends().get(0));

        contactsFlow.onNext(Optional.of(List.of(contact("binh", "Bình", "Bé Bông"))));
        UiState restored = vm.getUiState().getValue();
        assertEquals("Bé Bông", restored.getFriends().get(0).label());
    }
}
