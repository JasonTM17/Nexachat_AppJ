package com.nexachat.feature.feed.viewmodel;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.dto.PersonalWallpaperDto;
import com.nexachat.data.repository.PersonalWallpaperRepository;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.junit.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
public class PersonalWallpaperViewModelTest {
    @Rule public final InstantTaskExecutorRule rule = new InstantTaskExecutorRule();
    private final PersonalWallpaperRepository repo = mock(PersonalWallpaperRepository.class);
    private final PublishProcessor<Long> changes = PublishProcessor.create();
    private PersonalWallpaperViewModel vm;
    private final PersonalWallpaperDto saved = new PersonalWallpaperDto("one", "mint", null);

    @Before public void setup() {
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignore -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignore -> Schedulers.trampoline());
        when(repo.epoch()).thenReturn(1L);
        when(repo.current(1L)).thenReturn(true);
        when(repo.changes()).thenReturn(changes);
        when(repo.request(1L, null)).thenReturn(Single.just(new ApiResult.Success<>(saved)));
        vm = new PersonalWallpaperViewModel(repo);
        vm.refresh();
    }

    @After public void cleanup() { vm.onCleared(); RxAndroidPlugins.reset(); }

    @Test public void expiredPickerCannotWriteToNextSession() {
        var previous = vm.state().getValue();
        when(repo.current(1L)).thenReturn(false);
        changes.onNext(2L);
        vm.save(previous, "ocean", null);
        assertNull(vm.state().getValue());
        verify(repo, never()).request(anyLong(), any(PersonalWallpaperDto.class));
    }

    @Test public void revisionConflictRetainsWallpaperAndDoesNotRetry() {
        when(repo.request(eq(1L), any(PersonalWallpaperDto.class)))
                .thenReturn(Single.just(new ApiResult.HttpError<>(409, "SOCIAL_SETTINGS_CONFLICT")));
        vm.save(vm.state().getValue(), "ocean", null);
        assertTrue(vm.state().getValue().conflict());
        assertSame(saved, vm.state().getValue().value());
        verify(repo).request(eq(1L), argThat(d -> d != null && "one".equals(d.revision) && "ocean".equals(d.preset)));
    }

    @Test public void returningFromPhotoPickerDoesNotLoseSaveDuringResumeRefresh() {
        var beforePicker = vm.state().getValue();
        when(repo.request(1L, null)).thenReturn(Single.never());
        when(repo.request(eq(1L), any(PersonalWallpaperDto.class)))
                .thenReturn(Single.just(new ApiResult.Success<>(new PersonalWallpaperDto("two", null, "photo"))));
        vm.refresh();
        assertTrue(vm.state().getValue().busy());
        vm.save(beforePicker, null, "photo");
        assertFalse(vm.state().getValue().busy());
        assertEquals("two", vm.state().getValue().value().revision);
        assertEquals("photo", vm.state().getValue().value().photo);
    }

    @Test public void removalClearsPhotoAndPreset() {
        var empty = new PersonalWallpaperDto(null, null, null);
        when(repo.request(eq(1L), any(PersonalWallpaperDto.class)))
                .thenReturn(Single.just(new ApiResult.Success<>(empty)));
        vm.save(vm.state().getValue(), null, null);
        assertSame(empty, vm.state().getValue().value());
        assertFalse(vm.state().getValue().busy());
    }
}
