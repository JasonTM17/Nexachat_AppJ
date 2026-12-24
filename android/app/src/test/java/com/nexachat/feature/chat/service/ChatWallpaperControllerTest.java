package com.nexachat.feature.chat.service;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.repository.SettingsRepository;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
public class ChatWallpaperControllerTest {
    @Rule public final InstantTaskExecutorRule instantTasks = new InstantTaskExecutorRule();

    @Test
    public void syncedWallpaperTakesPrecedenceAndBlankConversationCannotWrite() {
        var conversations = mock(ConversationRepository.class);
        var settings = mock(SettingsRepository.class);
        var wallpaper = new ChatWallpaperController("", conversations, settings, new CompositeDisposable());
        wallpaper.sync("ocean", 34);
        wallpaper.setWallpaperDim(45);
        wallpaper.resetWallpaper();
        var state = wallpaper.state().getValue();
        assertEquals("ocean", state.getPresetKey());
        assertEquals(34, state.getDim());
        assertFalse(state.isBusy());
        wallpaper.sync(null, 0);
        assertTrue(wallpaper.state().getValue().isDefault());
        verifyNoInteractions(conversations, settings);
    }
}
