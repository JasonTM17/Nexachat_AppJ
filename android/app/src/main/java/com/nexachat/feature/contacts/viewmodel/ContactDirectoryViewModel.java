package com.nexachat.feature.contacts.viewmodel;

import androidx.annotation.NonNull;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.ContactDirectory;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.inject.Inject;

/**
 * Read-only directory of the signed-in owner's contacts, shared by screens
 * that need the private contact alias (Inbox, Chat, profile sheet) without
 * duplicating the contacts cache. Loading is triggered lazily when the shared
 * cache has no snapshot yet, and every alias save in ContactsRepository flows
 * back here so all observers refresh in place.
 */
@HiltViewModel
public final class ContactDirectoryViewModel extends ViewModel {

    private final ContactsRepository contactsRepository;
    private final MutableLiveData<ContactDirectory> directory =
            new MutableLiveData<>(ContactDirectory.empty());
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final AtomicBoolean loadInFlight = new AtomicBoolean(false);

    @Inject
    public ContactDirectoryViewModel(@NonNull ContactsRepository contactsRepository) {
        this.contactsRepository = Objects.requireNonNull(contactsRepository, "contactsRepository");
        Optional<List<Contact>> cached = contactsRepository.currentContacts();
        if (cached != null && cached.isPresent()) {
            directory.setValue(ContactDirectory.from(cached.get()));
        }
        Flowable<Optional<List<Contact>>> flow = contactsRepository.getContactsFlow();
        if (flow != null) {
            disposables.add(flow
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(this::onContacts, ignored -> { }));
        } else if (cached == null || cached.isEmpty()) {
            loadContacts();
        }
    }

    @NonNull
    public LiveData<ContactDirectory> getDirectory() {
        return directory;
    }

    private void onContacts(Optional<List<Contact>> optional) {
        if (optional == null || optional.isEmpty()) {
            loadContacts();
            return;
        }
        ContactDirectory next = ContactDirectory.from(optional.get());
        ContactDirectory current = directory.getValue();
        if (current != null && current.equals(next)) {
            return;
        }
        directory.setValue(next);
    }

    private void loadContacts() {
        if (!loadInFlight.compareAndSet(false, true)) {
            return;
        }
        disposables.add(contactsRepository.contacts()
                .subscribeOn(Schedulers.io())
                .doFinally(() -> loadInFlight.set(false))
                .subscribe(ignored -> { }, ignored -> { }));
    }

    @Override
    protected void onCleared() {
        disposables.clear();
        super.onCleared();
    }
}
